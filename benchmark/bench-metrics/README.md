# bench-metrics

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](README.zh-TW.md)

A server plugin that does the measuring: it records the number of ticks each player actually gets, and the duration of every tick of every region. The same jar can be installed on Paper, Folia, Canvas and LightCone 26.3.

The output format and control protocol are defined by [`contract/`](../contract/); this document only explains how this plugin does it.

## Building and testing

Run in `benchmark/`:

```
../gradlew :bench-metrics:build         # compile and test; the jar is in build/libs/
../gradlew :bench-metrics:hotPathCost   # measure the cost of each record
python bench-metrics/tools/check_contract.py   # check the replay output with the contract's code; run the tests first
```

The tests do not need a server:

- **Contract replay**: turns the contract's cases back into a series of ticks, goes through the whole control protocol with a virtual clock, and the measured data must be the same as the original.
- **Concurrency stress**: 4 threads tick while region changes, merges, splits, joins and leaves happen at random; the final totals must match an independent calculation.
- **Failure paths**: missing internal classes, a full buffer, a file that already exists and similar cases must all report errors.

## Usage

The runner starts the server with `-Dbench.runDir`, `-Dbench.runId` and `-Dbench.t0UnixMs`. If any of them is missing, the plugin disables itself. All later commands are sent from the console, in the form `bench-metrics <JSON>`.

## How it measures

| Data | Source |
| --- | --- |
| Player tick count | Each player runs a task every tick through the public entity scheduler. The task follows the player from region to region, so the counter never has to be moved |
| Region tick duration | The public `ServerTickEndEvent`. A regionized server fires it at the end of each region's tick, on that region's thread |
| Region list, player count, entity count, chunk count | On regionized servers, read from internal classes (`server/FoliaHandles`); Paper is always a single `server` and only public API is used |

The internal members of regionized servers are checked once at startup. If any is missing, the plugin sends `region_source_failed` and does not output empty data. During measurement it also checks the number of events against the server's own tick counter; a difference of more than 2 also counts as a failure. When the server's region structure changes, only the `RegionSource` implementation has to be replaced.

- Tick threads write only their own counters and ring buffers; they allocate no objects, take no locks and write no files. Sampling and file writing each have their own thread.
- The buffers and the file write queue are bounded; if they fill up, the measurement fails.
- Adjacent buckets share the same snapshot on their boundary, so no tick is lost or counted twice.
- When a region appears or disappears in the middle of a bucket, only ticks that end between the first and last snapshots are counted. The number not counted is written in a log warning.
- Durations do not include work run between two ticks, such as chunk tasks.
- A player's first tick after joining is the starting point of the timing and is not counted in `ticks`.
- Only players with names in the `b0000` format are recorded; others are skipped with a warning.

## Recording cost

Measured with `hotPathCost` on the development machine (JDK 25, Windows, with other work running at the same time), 80 million of each:

| Action | Frequency | Median | P99 | Allocation |
| --- | --- | --- | --- | --- |
| Player count (including looking up the region) | Once per player per tick | 17 ns | 172 ns | 0 bytes |
| Region tick record (including looking up the region and reading the clock) | Once per region per tick | 37 ns | 180 ns | 0 bytes |

Each figure is an average over 20,000 consecutive calls; the median and P99 are taken from 4000 rounds. With 1000 players, one tick totals about 17 microseconds, which is 0.03% of 50 milliseconds.

The cost includes only the plugin's own code, not the time the server spends calling the scheduler and events. The difference between running with and without the plugin has to be measured on a server.

## What to verify on the first server run

Unit tests cannot confirm the following:

1. The same jar loads on Paper, Folia, Canvas and LightCone, and the `regionSource` in `ready` is `paper`, `folia`, `canvas` and `lightcone` respectively.
2. The JSON received by the console has not had its quotes or whitespace rewritten, and `BENCH` lines match the contract's format.
3. When a regionized server has several regions, every region has samples, and no `region_source_failed` appears.
4. At 20 TPS each player gets about 100 ticks per bucket. The total stays continuous when crossing a region boundary, and `regionChanges` increases.
5. When two players come close and then move apart, `isNew` and `isGone` match the actual merges and splits, and the uncounted ticks in the log are only a tiny fraction.
6. Stall one region for 10 seconds: the other regions keep producing output, and the stalled players have 0 `ticks` and about 5 `seconds`.
7. Counting continues after a player dies and respawns or changes worlds, and the player no longer appears after leaving.
8. On LightCone, this plugin runs natively, without being queued and without requiring exclusive access.
9. The whole run directory passes `contract/validate.py --run-dir`.
10. For the same scenario with and without the plugin, the median MSPT differs by less than 1%.
