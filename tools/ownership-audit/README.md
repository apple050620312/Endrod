# Ownership audit

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](README.zh-TW.md)

A Java agent used only for testing. While the server runs, it automatically finds cases where a thread that should not touch a piece of world data writes to it. Do not use it on a production server: it makes the server slower and uses more memory.

## Usage

```
bash tools/ownership-audit/build.sh
```

You need these prepared first (all under `.cache/`, not in version control):

- The server jar to check, and a library list `base.json` that you write yourself: `jar` is the file name of the server jar in the same folder, and `libs` lists the absolute path of every library jar. The folder is given by the environment variable `AUDIT_BASE` and defaults to `.cache/devbase-next`.
- JDK 25, given by `AUDIT_JDK`.
- The single-jar JUnit Console at `.cache/parallel-lab/lib/junit.jar`. You can download `junit-platform-console-standalone` from Maven Central.
- The Python in `.venv`, used only to read `base.json`.

The script produces `.cache/ownership-audit/ownership-audit.jar`. Add one line before the first line of the server's launch argument file (`java.args`):

```
-javaagent:<absolute path of the project>/.cache/ownership-audit/ownership-audit.jar
```

The server must be started with `-cp`; `-jar` cannot be used. When the server stops, the console prints a one-line summary, and the full report is in `logs/ownership-audit-<time>.txt` in the server folder:

```
AUDIT 違規 3 種 128 次，已允許 2 種 40 次，報告 ...
```

(Meaning: 3 kinds of violations occurring 128 times; 2 kinds allowed, occurring 40 times; then the report.)

- When there is no problem it is `AUDIT 違規 0 種 0 次` (0 kinds of violations, 0 times). A script must check the whole line: it starts with `AUDIT 違規 0 種` and contains no `；`.
- When `不可以採用` (must not be used), `工具警告` (tool warning) or `工具內部錯誤` (tool internal error) appears, the result must not be used; look at the top of the report first. Usually this means the server renamed a method, and updating `Targets.java` is enough.

Options go after the jar path, for example `ownership-audit.jar=reads=true,allow=extra.txt`:

| Option | Effect |
| --- | --- |
| `reads=true` | Also checks reads. There will be many known harmless cases, and it is slower |
| `allow=<file>` | Adds another allow list |
| `out=<file>` | Location of the report |
| `fault=ownership` | For testing the tool: makes the server's ownership check always answer "yes" |

## What it checks

The targets are entities, block entities and chunks (including sections, heightmaps and scheduled blocks) that are already in the world, the entity lists of chunks, and region data (`RegionizedWorldData`, `TrackerPass` and so on). Objects under construction, not yet added or already removed are not checked. An entity in the middle of a teleport belongs to no region, so only simultaneous writes are checked for it. Item stacks have no fixed owner, so only simultaneous writes are checked for them.

| Kind | Meaning |
| --- | --- |
| `沒有擁有權` (no ownership) | The thread's current region is not this object's region |
| `區域正由別的執行緒執行` (region is being run by another thread) | At the time of the write, the object's region is being run by another thread |
| `同時寫入` (simultaneous write) | Another thread wrote the same object within a tick that has not ended yet. Uses no ownership information at all |
| `平行階段寫入` (write during a parallel phase) | The region is doing read-only parallel computation |
| `對方停在操作中途` (the other side stopped mid-operation) | A thread with exclusive access writes to a region whose own thread is stopped partway through a unit of work |
| `對方停在通知外掛之前` (the other side stopped before notifying a plugin) | Same as above, but the thread is waiting for the token right before it notifies a plugin. The coordinator allows a thread with exclusive access to use such a region, so this kind is on the allow list |
| `沒有擁有權的讀取` (read without ownership) | The object being read does not belong to the thread's current region. Only checked with `reads=true` |

One write can match several kinds at once. The first two look up the regionizer's data directly and do not call `TickThread.isTickThreadFor`, so they still catch problems when that check is written wrongly.

## How it works

When a class is loaded, checks are inserted before every field write, array write and collection write. Each object gets one extra field that remembers the thread that last wrote it and that thread's unit of work. Within the same unit of work, the same object gets a full check only once.

- For subordinate objects such as inventories, attributes and sections, the owner is recorded when they are stored in the owner's field, and writes are attributed to the owner.
- Merges and splits move data while holding the regionizer's lock, so ownership is not checked for them, but simultaneous writes are still checked.

## What it cannot catch

- Errors that did not actually happen. Only code executed during testing is checked.
- Writes through reflection, `VarHandle`, `Unsafe` or native code.
- Writes done by a library after a collection is passed to it.
- Classes not listed in `Targets.java`, for example individual AI goals, `AttributeInstance`, connections and packet handlers, and data shared by the whole world (scoreboard, raids, maps).
- Reading half-written data. `reads=true` only checks whether the reading thread has ownership.
- Losing ownership after the first check within the same unit of work. The exception is an entity leaving the region: later writes are checked again.

## Allow list

`src/main/resources/allow.txt`; each line is `kind | written field | method that must appear in the stack trace | reason`. List only cases that are certainly harmless, and make each entry narrow enough not to hide other errors. A violation with one extra kind does not count as allowed.

## Tests

`build.sh` runs the offline tests, rewrites every class of the server jar once and checks it with the JDK's verifier, then loads the real classes with the agent attached to confirm that each one has been rewritten. Adding `--plugins` also compiles two test plugins:

- `audit-faults.jar`: seeded faults. Prints `AUDIT FAULTS DONE` when finished. It damages world data and must be used only on a throwaway world.
- `audit-play.jar`: ordinary play with 20 bots, including merges and splits, teleports, combat, redstone and hoppers. Prints `AUDIT PLAY DONE` when finished.
