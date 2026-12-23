# Control protocol

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](PROTOCOL.zh-TW.md)

The runner is the only controller. It controls three components:

| Component | How commands are sent | How events are received |
| --- | --- | --- |
| `scenario` (plugin `bench-scenario`) | Server console: `bench-scenario <JSON>` | `BENCH <JSON>` in the server log |
| `metrics` (plugin `bench-metrics`) | Server console: `bench-metrics <JSON>` | `BENCH <JSON>` in the server log |
| `loadgen` | One JSON value per line on stdin | One JSON value per line on stdout |

For the formats, see `schemas/<component>-command.schema.json` and `schemas/<component>-event.schema.json`. The machine-readable version of the states and timeouts is `protocol/state-machine.json`; if the two differ, that file decides.

## 1. Transport rules

**Console commands**: the command name, one space, then the JSON. The JSON must be compacted to one line with no whitespace characters anywhere, including inside strings. If the plugin receives more than one argument, it replies `bad_request`. Only commands from the console are accepted.

```text
bench-scenario {"seq":3,"cmd":"check","step":0}
```

**`BENCH` events**: the plugin writes `BENCH ` followed by single-line JSON with its own logger at INFO level. The JSON uses only ASCII, with other characters written as `\uXXXX`, and the whole line is at most 8 KiB. The runner applies this rule to each log line and ignores lines that do not match:

```text
(?:^|\s)BENCH (\{.*\})\s*$
```

The server must turn off terminal color codes, so that control characters do not get mixed into the JSON. See `examples/server-log.txt` for an example.

**loadgen**: stdout may contain only event JSON; ordinary messages go to stderr, and each line is flushed immediately after it is written. Closing stdin counts as receiving `quit`; the `seq` of `bye` is then the previous `seq` plus 1.

## 2. Launch parameters

Server JVM: `-Dbench.runDir=<run directory>`, `-Dbench.runId=<runId>`, `-Dbench.t0UnixMs=<milliseconds>`. Both plugins read their parameters from `<run directory>/scenario.json`.

loadgen:

```text
--host 127.0.0.1 --port <port> --run-dir <run directory> --run-id <runId> --t0-unix-ms <milliseconds>
```

loadgen must refuse to start when `--host` is not a loopback address. Bot names are `b0000`, `b0001`, and so on, and they connect in numeric order. Exit codes: 0 is a normal exit after sending `bye`, and 2 is `fatal`. After sending a `fatal` for a startup failure, it exits immediately; after a `fatal` while running, it stays in `FAILED` and exits only on `quit`.

## 3. Commands and replies

1. Every command carries `seq`. For each component it starts at 1 and increases by 1 each time.
2. Every command ends with exactly one final reply carrying the same `seq`: either a success event or `error`.
3. Before its final reply, `measure` must also send one `measuring`, which means the measurement has been scheduled.
4. `progress` is optional progress information, not a final reply.
5. A component can have only one unfinished command at a time. The exceptions are `abort`, `close` and `quit`, which can interrupt a command in progress. The interrupted command must first end with `error` (with `code` `aborted`), and then the success event of the interrupting command is sent.
6. Messages without `seq` are unsolicited notifications: `ready`, `sample`, `joined`, `player_left`, `fatal`.
7. When `error.recoverable` is `true`, the component returns to the state it was in before receiving the command, with no side effects left; when it is `false`, the component enters `FAILED`.
8. `fatal` means the component cannot continue and goes straight to `FAILED`. In `FAILED` only `abort`, `close` and `quit` are accepted.
9. When `seq` cannot be read: the plugins reply `error` (`bad_request`), with `seq` set to the previous one plus 1; `loadgen` sends `fatal`. The runner treats both the same way, as `harness_error`.

### `scenario`

| Command | Allowed states | In progress | Success event → new state | Timeout |
| --- | --- | --- | --- | --- |
| `build` | `READY` | `BUILDING` | `built` → `BUILT` | 1200 s |
| `prepare` | `READY` | `PREPARING` | `prepared` → `PREPARED` | 300 s |
| `step` | `PREPARED`, `STEP_READY`, `CHECKED`, `STEP_DONE` | `STEPPING` | `step_ready` → `STEP_READY` | 300 s |
| `check` | `STEP_READY`, `CHECKED` | `CHECKING` | `checked` → `CHECKED` | 60 s |
| `measure` | `CHECKED` | `ARMING` → `MEASURING` | `measured` → `STEP_DONE` | `measuring` 10 s; `measured` 60 s after the window ends |
| `finish` | `PREPARED`, `STEP_READY`, `CHECKED`, `STEP_DONE` | `FINISHING` | `finished` → `FINISHED` | 120 s |
| `abort` | Any except `BOOT` and finished states | `ABORTING` | `aborted` → `ABORTED` | 60 s |

- `build`: places the blocks needed by all steps in an empty world, without spawning mobs. Used only when making the golden world.
- `prepare`: loads the relevant chunks, computes the structure hash and compares it with the `structureSha256` carried by the command, replying `structure_mismatch` if they differ. When done, it releases the chunk tickets it added.
- `step`: teleports the players to this step's positions, and adds or removes mobs as needed. `step` is the execution order and `scenarioStep` is the index into `scenario.steps`. S8 writes `manifest.json` here.
- `check`: checks the preconditions. `pass` is true when every item whose `pass` is not `null` holds. A `pass` of `false` is still a successful reply, and the runner decides to abort.
- `measure`: performs the scenario's actions and counting within the window; after the window ends, it finishes writing `rigs.ndjson` and then replies `measured`. For scenarios other than S3 and S8, `lines.rigs` is 0.
- `finish`: stops all actions triggered by the plugin and waits for dropped items to land. It does not remove mobs or items, because the checks after the server stops need them; the next run restores the golden world.
- `abort`: stops as soon as possible, with no guarantee of leaving usable data.

### `metrics`

| Command | Allowed states | In progress | Success event → new state | Timeout |
| --- | --- | --- | --- | --- |
| `watch` | `READY`, `WATCHING`, `IDLE` | `WATCH_PENDING` | `watching` → `WATCHING` | 30 s |
| `measure` | `WATCHING` | `ARMING` → `MEASURING` | `measured` → `IDLE` | `measuring` 10 s; `measured` 30 s after the window ends |
| `close` | Any except `BOOT` and `CLOSED` | `CLOSING` | `closed` → `CLOSED` | 30 s |

- `watch`: starting from the `watching` reply, sends one `sample` every `windowSeconds` seconds, with `window` increasing from 0. No more `sample` is sent after `measuring` has been sent.
- `regionCount` and `chunks` in `sample` are the number of regions and the total number of chunks at the end of that period; `msptMedianMax` is the largest of the individual `msptP50` values (nearest-rank) of the regions with players during that period, or `null` when there is no data.
- `measured`: sent only after all lines have been written to disk; `lines` is the number of lines written for this step.
- Measuring and replying must happen on separate threads. Even when the server is stuck, sampling must still happen on time and `measured` must still be sent.
- Only players with names in the `b0000` format are recorded; others are skipped, with one warning in the log. A world created after `ready` is not in `server.worlds`, and reading its regions replies `region_source_failed`.

### `loadgen`

| Command | Allowed states | In progress | Success event → new state | Timeout |
| --- | --- | --- | --- | --- |
| `join` | `READY` | `JOINING` | `bots_ready` → `JOINED` | 60 s after the last bot's scheduled connection |
| `path` | `JOINED` | `PATH_PENDING` | `path_set` → `JOINED` | 10 s |
| `measure` | `JOINED` | `ARMING` → `MEASURING` | `measured` → `JOINED` | `measuring` 10 s; `measured` 30 s after the window ends |
| `leave` | `JOINED` | `LEAVING` | `left` → `LEFT` | 30 s |
| `quit` | Any except `BOOT` and `EXITED` | `QUITTING` | `bye` → `EXITED` | 30 s |

- `join`: starting from number 0, connects one bot every `intervalMs` milliseconds, `count` bots in total. Sends `bots_ready` once all have entered the game and answered their first position sync. If any bot cannot connect, it replies `error` (`join_failed`, with `recoverable` `false`); a single bot that has not entered the game within 55 seconds counts as unable to connect. A disconnect before entering the game only produces `join_failed`, with no separate `player_left`.
- `path`: sets how all bots move. The anchor is the position the server most recently synced to that bot, so after a teleport the new position is used automatically. `square` starts at the anchor and walks `sideBlocks` blocks each toward +X, +Z, −X and −Z, advancing `blocksPerTick` blocks every 50 milliseconds. The position is determined only by the number of steps and there is no randomness, so no seed is needed. Without a `path`, the mode is `stand`.
- Each bot sends its position once every 50 milliseconds, even when standing still. `moves` in `loadgen.ndjson` is the number of position packets sent within the bucket.
- `measured.minMovesPerSec` is, for each bot, the sum of `moves` over the whole window divided by the sum of `seconds`; the minimum is taken.
- There is no automatic reconnection. On an unexpected disconnect, it sends `player_left` and writes a `leave` line in `loadgen.ndjson`. `measure` still continues until the window ends.
- `rate` lines in `loadgen.ndjson` are one per bucket per bot and are written only within the measure window. After a bot has left, a line is still written for every bucket, with `seconds` counting only the time it was online.

## 4. Time alignment for `measure`

The runner sends the three components a `measure` with identical contents (except `seq`):

- `measureStartT` = `t` at the time of sending + 15000.
- Bucket k is `[measureStartT + k × 5000, measureStartT + (k + 1) × 5000)`.
- `buckets` = `measureSeconds` ÷ 5.

If there are less than 500 milliseconds left until the start when a component receives it, the component replies `start_in_past` (with `recoverable` `true`). The runner does not retry: other components may already have scheduled the measurement, so it aborts right away and records `harness_timeout`.

## 5. Flow of one run

1. Create the run directory, choose `t0UnixMs`, write `scenario.json`, restore the golden world, and start writing `os.ndjson` and `control.ndjson`.
2. Start the server and wait for `ready` from both plugins (180 seconds). Compare `scenarioId`, `scenarioVersion` and `serverKind`.
3. `scenario.prepare`.
4. Start loadgen, wait for `ready` (30 seconds), send `join`, then send `path` (contents taken from `params.movement`).
5. For each step:
   1. `scenario.step`.
   2. `metrics.watch`, with `windowSeconds` taken from `timing.warmup` (step 0) or `timing.settle` (other steps).
   3. Wait until stable (section 6).
   4. `scenario.check`; abort if `pass` is `false`.
   5. Send `measure` to all three components at once and wait for all three `measured`.
6. `scenario.finish` → `loadgen.leave` → `loadgen.quit` → `metrics.close`.
7. Send `stop` on the console and wait for the server to exit (120 seconds).
8. Write `run.json`, update `comparison.json`, then run the verifier and the report tool.

Making the golden world: start the server → `scenario.build` → `metrics.close` → stop the server → compress the world and compute its SHA-256. All arms of the same comparison must use the same archive. `worldSha256` is the hash of the archive file itself; `structureSha256` is computed by the plugin, so only results from the same version of the plugin are guaranteed to be comparable.

## 6. Deciding stability

The runner looks at the last three `sample` events. The server is stable only when all of the following hold:

1. At least `minSeconds` have passed since `watching`.
2. The three `regionCount` values are the same.
3. The maximum and minimum of `chunks` differ by no more than 1% of the maximum.
4. None of the `msptMedianMax` values is `null`, and their maximum and minimum differ by no more than `max(median × 5%, 1 millisecond)`.

When it is still not stable after `maxSeconds`:

- Step 0: abort, recorded as `invalid` with reason `warmup_unstable`.
- Other steps: measure as usual, and record `settled` as `false` in `run.json`. Repeatedly changing at the merge boundary is itself a result.

## 7. Error handling

| Situation | `validity.status` | Reason code |
| --- | --- | --- |
| The server process exits before the runner sends `stop` | `failed` | `server_crash` |
| It still has not exited 120 seconds after `stop` | `failed` | `server_hang` |
| The server log shows ERROR or FATAL with a stack trace, and it was not logged by a test plugin | `failed` | `server_exception` |
| `player_left` is `kicked` or `connection_lost` | `failed` | `bot_kicked` |
| `player_left` is `client_error` | `invalid` | `bot_disconnect_client` |
| `checked.pass` is `false` | `invalid` | `precheck_failed` |
| `measured.pass` from `scenario` is `false` | `invalid` | `postcheck_failed` |
| Any component sends `fatal` or replies `error` | `invalid` | `harness_error` |
| A command times out, or `start_in_past` | `invalid` | `harness_timeout` |
| An environment check fails | `invalid` | See section 7 of [METRICS.md](METRICS.md) |

- When several situations apply, all codes are written to `reasons`; a single `failed` code makes the status `failed`.
- A server exit also causes disconnects and timeouts. `server_crash` must be included; recording only the disconnects is not allowed.
- When aborting is needed: send `abort` to `scenario`, `quit` to `loadgen` and `close` to `metrics`, then stop the server. When the server does not respond, the runner may force-terminate only processes it started itself.
- A step that was not fully measured is recorded as `aborted` in `run.json`, and one that had not started as `skipped`.
- When `loadgen` exits without sending `bye`, the runner aborts the run, records it as `invalid` with reason `harness_error`, and writes this line in `runner.log`: `[<t>] harness_error：loadgen 提早結束，結束代碼 <代碼>` (meaning "loadgen exited early, exit code", followed by the code). The format of this line is fixed. `--run-dir` accepts an unfinished `loadgen` conversation only when this line exists, the status is `invalid`, the reasons include `harness_error`, and some step was not fully measured. "Unfinished" includes a last command with no reply, or stopping in a state where it has not yet left. Any other unfinished conversation is an error.
- The files of an `invalid` run must be kept, and the whole pair is run again with `attempt` increased by 1. Running only one side again is not allowed.

`error.code`:

| Code | Meaning |
| --- | --- |
| `bad_request` | The JSON does not match the schema |
| `bad_state` | The current state does not accept this command |
| `busy` | The previous command has not finished |
| `scenario_mismatch` | `scenario.json` is missing or invalid, the step does not exist, or the server's view distance or simulation distance does not match `profile` (checked by the `scenario` component) |
| `structure_mismatch` | The structure hash does not match |
| `start_in_past` | The measurement start time is too close or already past |
| `spawn_failed`, `teleport_failed`, `join_failed` | Spawning mobs, teleporting or connecting failed |
| `region_source_failed` | Region data cannot be read |
| `io_error` | Reading or writing a file failed |
| `timeout` | Work that the component itself was waiting for timed out |
| `aborted` | Interrupted by `abort`, `close` or `quit` |
| `internal` | Any other unexpected error |
