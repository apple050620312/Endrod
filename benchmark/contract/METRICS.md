# Metric calculation specification

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](METRICS.zh-TW.md)

The inputs are `players.ndjson`, `regions.ndjson`, `rigs.ndjson` and `run.json`. The output is `summary.json`. All calculations are done within a single step first; `derived`, which spans steps, is computed afterwards.

Common rules:

- Use double-precision floating point, and do not round during the calculation or in the output. A tolerance of 0.000001 is allowed when checking results.
- **Median**: sort and take the middle value; with an even number of values, take the average of the middle two.
- **MSPT percentiles (including P50)**: nearest-rank. Sort the n values in ascending order; the p-th percentile is the value at position `⌈p ÷ 100 × n⌉`.
- When there is no data the value is `null`. Do not fill in 0 or 20.

## 1. How player data is sampled

`bench-metrics` keeps a counter for each player, adds 1 for every tick the player goes through, and remembers the region of that tick. A separate thread reads the counters at each bucket boundary and subtracts to get `ticks`; `seconds` is the actual monotonic clock interval between the two reads.

One line is written per bucket for each player who was online at any time during that bucket:

| Situation | Handling |
| --- | --- |
| Online for the whole bucket | `seconds` is about 5 |
| Joins during the bucket | Counted from the first tick |
| Leaves during the bucket | Counted until leaving; the player does not appear in later buckets |
| Their region stalls | The counter does not move. `ticks` is 0, `seconds` still counts, and `regionId` is the region of the last tick |
| Changes region | The counter keeps accumulating across regions, and the pause during a teleport is included. `regionId` is the region of the last tick, and `regionChanges` is the number of changes within the bucket |

## 2. How region data is sampled

A separate thread takes a snapshot of all regions every 500 milliseconds, including one at the start and one at the end of each bucket; adjacent buckets share the snapshot on their boundary. One line is written per bucket for each region that appears in any snapshot of that bucket:

- `seconds`: the interval between the first and last time it was seen within the bucket. 0 if it was seen only once.
- `ticks`: the difference in the tick count between those two snapshots.
- `isNew`: it did not exist at the first snapshot in the bucket. `isGone`: it did not exist at the last snapshot in the bucket.
- `players`: the maximum across the snapshots. `entities`, `chunks`: the values last seen.
- `msptSamples`: the duration of every tick that ended during the period covered by `seconds` (from the first to the last time it was seen within the bucket). Order does not matter, and there are at most `ticks + 1` of them. A long tick spanning several buckets is recorded in the bucket where it ends. `msptP50`, `msptP95` and `msptMax` are computed from it; all three are `null` when it is an empty array or `null`.
  - The duration covers only the tick itself, not work run between two ticks, such as chunk tasks.
  - For a region that appears or disappears during a bucket, ticks ending outside this period are not written to the file, and the component must record in the log how many were not counted.
- `util`: `min(1, sum of msptSamples ÷ (seconds × 1000))`; `null` when `seconds` is 0, or when `msptSamples` is an empty array or `null`. It is the fraction of time taken by ticks themselves and will be lower than the thread's actual utilization.

| Situation | Handling |
| --- | --- |
| Split | A new region gets a new id. If the original id disappears, mark it `isGone`; if it still exists, keep using it |
| Merge | The surviving region keeps its original id, and the ones that disappear are marked `isGone` |
| Stalled | Snapshots still see it and `ticks` is 0, so its TPS is 0. The previous TPS must not be carried over |
| No players | Written as usual, with `players` 0 |
| Server without regions | One line per bucket, with `regionId` `server` and `ticks` equal to the server tick count |
| Special scheduling units that handle global work | Not written |

A region id must not be reused within the same server start. A player's `regionId` must appear in `regions.ndjson` for the same bucket. When the snapshots miss a region that existed for less than 500 milliseconds, the player counter adds a line for it: `seconds` and `ticks` are 0, `msptSamples` is an empty array, and `isNew` and `isGone` are both `false`, so it does not count toward appearances or disappearances.

`players` is a maximum, so the sum of `players` over all regions may exceed the number of online players. It must not be used to count players.

## 3. Basic definitions

- **Qualifying**: `seconds ≥ 2.5` (half a bucket, including exactly 2.5). This applies to both players and regions; lines that do not qualify take no part in any TPS calculation.
- **TPS**: `min(20, ticks ÷ seconds)`. Going above 20 because of catch-up earns nothing extra; the raw value can be recovered from `ticks` and `seconds`.
- **B**: the number of buckets the window should have, equal to `measureSeconds ÷ 5`.

`buckets` in `summary.json`: `expected` is B; `players`, `regionsWithPlayers` and `regionsAll` are the numbers of buckets that have, respectively, at least one qualifying player, one qualifying region with players, and one qualifying region.

## 4. Metrics for each step

### Perceived TPS `perceivedTps`

```text
value of bucket b  P(b) = average TPS of all qualifying players in the bucket
value of the step       = average of P(b), counting only buckets with qualifying players
```

`perceivedTpsByRegion` uses the same formula, but replaces the player's TPS with the TPS of the region that `regionId` refers to in the same bucket. If that region does not qualify, the player is left out of that bucket. The two are usually equal; they differ while a player is crossing regions or a region has just split. `perceivedTps` is the primary one.

### Share of lagging players `laggedPlayerRatio`

```text
L(b)              = number of qualifying players with TPS < 15 in the bucket ÷ number of qualifying players
value of the step = average of L(b), counting only buckets with qualifying players
```

Exactly 15 does not count as lagging.

### Worst-region TPS `worstRegionTps`

It is computed in two groups: `withPlayers` looks only at qualifying regions with `players > 0` (primary), and `all` looks at every qualifying region.

```text
within bucket b, sort the region TPS values in ascending order as r1 ≤ r2 ≤ …
rank[k](b)        = rk
meanOfWorst[k](b) = (r1 + … + rk) ÷ k
k = 1, 5, 10, 20; when a bucket has fewer than k regions, it has no value

value of the step = median of the buckets that have a value; null when fewer than half of B have one
min               = the smallest r1 across all buckets
```

- Exactly half is enough to compute.
- When there are fewer than k regions, do not pad with other regions or with 20.
- On a server without regions only k = 1 has a value, equal to the server TPS; the report must note that it means something different.

### Groups `groups`

`load.groups` in `run.json` decides which group each bot belongs to. Each group is computed using only its own players:

- `perceivedTps`, `laggedPlayerRatio`: same formulas as above.
- `perceivedTpsMedian`: the median of P(b).
- `msptP50`, `msptP95`, `msptP99`, `msptMax`: for each bucket, find the `regionId` of the group's qualifying players, then combine all `msptSamples` of those qualifying regions and compute. The same region in the same bucket is counted only once.

### Auxiliary metrics `aux`

| Field | Definition |
| --- | --- |
| `msptP50`–`msptMax` | Computed from the combined `msptSamples` of all qualifying regions with players |
| `regionCountMedian` | Median of the number of qualifying regions per bucket; `null` when there is no data at all |
| `regionsCreated`, `regionsGone` | Number of lines where `isNew` or `isGone` is `true`, including lines that do not qualify |
| `serverCpuCores`, `loadgenCpuCores` | Average of the non-`null` values in `os.ndjson` within the window, in logical processors |
| `gcPauseTotalMs`, `gcPauseP99Ms` | Sum and 99th percentile of the stop-the-world GC pauses that started within the window |
| `allocationMbPerSec` | Amount allocated within the window ÷ number of seconds, estimated from GC logs |
| `heapAfterGcMb` | Median heap usage after each GC within the window |

If any line being combined has `msptSamples` equal to `null`, all MSPT values of that group are `null`. GC fields are `null` when there is no data; when there is no GC within the window, `gcPauseTotalMs` is 0 and `gcPauseP99Ms` and `heapAfterGcMb` are `null`. The average of per-bucket P95 values must not be used as the P95 of the whole window.

### Separation state and rigs `outcome`

This is judged from the first two groups in `load.groups`. For each bucket, collect the `regionId` of the qualifying players of the two groups separately:

- No id in common: the bucket is `separated`.
- Any id in common: the bucket is `merged`.
- Either group has no qualifying players: skip the bucket.

`separationState`: if all buckets agree, it is that state; otherwise it is `mixed`; with no usable bucket it is `null`. `merges` is the number of times adjacent usable buckets change from `separated` to `merged`, and `splits` is the reverse.

`rigsPass`: `true` only if every rig in this step passes the rig rules in section 6; `null` for scenarios without rigs.

## 5. Results across steps `derived`

Fields that do not apply are `null`. The calculation does not depend on the order in which the steps ran.

**S1b `separation`**, with `approach` and `retreat` computed separately:

- `minSeparatedChunks`: going down from the largest distance, the last distance in the unbroken run of `separated`. `null` when the largest distance is already not `separated`.
- `maxMergedChunks`: the largest distance whose state is not `separated`, or `null` if there is none. `mixed` counts as not yet separated.

**S2 `maxEntityCount`**: going up from the smallest count, the last count in the unbroken run where `groups.hotspot.perceivedTps` meets the threshold (≥ 15, ≥ 19.5). `null` when the smallest count already misses it.

**S3 `fullSpeedDistanceChunks`**: going down from the largest distance, the last distance in the unbroken run that satisfies "`groups.neighbor.perceivedTpsMedian` ≥ 19.5 and `rigsPass` is `true`".

Stop at the first level that fails; levels that pass after it do not count.

## 6. Correctness

### Rigs

Let N = `ticks`, C = `count`, T = `periodTicks`, and S = the median, over the players of the group the rig belongs to, of each player's total `ticks` in this step. Both conditions must hold:

1. `|C × T − N| ≤ T`, meaning the count differs from the expected number by no more than 1. Failure reason `count_mismatch`.
2. `N ≥ 0.9 × S`. When players tick normally but the rig is stalled, condition 1 would wrongly call it correct, so this is checked separately. Failure reason `frozen`.

When an expected rig has no matching line, the failure reason is `missing` and `rigsPass` is `false`. Expected number = two groups × (`clocksPerSite` + `hoppersPerSite`). When several reasons apply, record the first in the order `missing`, `frozen`, `count_mismatch`.

### `correctness.json`

| Check | Applies to | Pass condition |
| --- | --- | --- |
| `items` | S8 | The total of each kind of `trackedItems` in the save files equals the manifest. Sources include containers, dropped items, player inventories and cursors, and items carried by mobs |
| `entities` | S8 | Each UUID in the manifest appears exactly once, and there is no mob of the same kind outside the manifest |
| `clocks`, `hoppers` | S3, S8 | Every rig in every step passes |
| `churn` | S8 | The totals of `merges` and `splits` over all steps reach `minMerges` and `minSplits`. `null` on a server without regions |

- Too little `churn` is `inconclusive`, not `fail`: it means the case that was meant to be tested did not happen.
- When the save files cannot be read, or the server did not stop normally, `items` and `entities` are `inconclusive` and the counts are `null`.
- Overall `status`: `fail` if any check is `fail`; otherwise `inconclusive` if any check is `inconclusive`; otherwise `pass`.
- `correctness.failedChecks` in `summary.json` lists the checks whose `status` is not `pass`.

## 7. Environment validity

The checks below look only at the environment, not at TPS, to avoid cherry-picking results. `checks` records the actual values; when something cannot be measured, `value` and `pass` are `null`.

| `validity.checks` field | Computed over: all measure windows | Pass condition | Code on failure |
| --- | --- | --- | --- |
| `backgroundCpuMedianPct` | Median CPU of other processes | ≤ 10 | `background_cpu` |
| `backgroundCpuP95Pct` | Same, 95th percentile (nearest-rank) | ≤ 25 | `background_cpu` |
| `canaryDriftPct` | Time taken by a fixed workload before and after the run; the larger of the differences from that day's baseline | ≤ 5 | `canary_drift` |
| `availableMemoryMinMb` | Minimum of `availableMb` | ≥ 1536 | `low_memory` |
| `hardFaultSeconds` | Longest number of consecutive seconds with `pagesInputPerSec` above 500 | ≤ 10 | `hard_faults` |
| `cpuFrequencyDriftPct` | Relative difference between the averages of `cpuPerfPct` in the 30 seconds before and after | ≤ 5 | `cpu_frequency_drift` |
| `loadgenMinMovesPerSec` | Minimum of `minMovesPerSec` over all steps | ≥ 19.5 | `loadgen_rate` |
| `clientDisconnects` | Number of `client_error` disconnects | ≤ 0 | `bot_disconnect_client` |

```text
CPU of other processes (%) = cpuTotalPct − 100 × (serverCpuCores + loadgenCpuCores + harnessCpuCores) ÷ logicalCores
values below 0 count as 0; a second is skipped when a process value is null
```

When comparing:

- An `invalid` run is left out of the comparison and the whole pair is run again. An `invalid` that keeps happening to only one arm must be reported as a result.
- A `failed` run is left out of the paired differences, but the number of failures of each arm must be listed. A player who drops out partway removes a lagging player from the denominator, so the numbers may actually look better. A failed arm therefore must not be claimed as an improvement.
- If the same jar has not passed S8, a performance improvement must not be claimed.

## 8. Hand-computed cases

`metrics-cases/<case>/` contains:

- `case.json`: the scenario id, the groups, and each step's number, bucket count B and parameters.
- `players.ndjson`, `regions.ndjson`, `rigs.ndjson` (only when there are rigs).
- `expected.json`: some of the fields of `summary.json`. Only the fields written there are compared.

To keep hand calculation easy, `msptSamples` deliberately holds only a few values, and in every case other than 04 it is an empty array. Case 05 lists only some of the rigs and its `case.json` has no rig counts, so the `missing` rule in section 6 is not applied.

### 01-edge-cases

Three buckets. `groupA` is b0000 and b0001; `groupB` is b0002 and b0003.

| Bucket | What happens | Player TPS | Perceived TPS | By region | Share of lagging players |
| --- | --- | --- | --- | --- | --- |
| 0 | `w0:3` has no players, 10 TPS | 20, 20, 12, 12 | 16 | 16 | 2/4 |
| 1 | `w0:2` splits into `w0:4` and `w0:5` at 2 seconds; `w0:3` stalls; `w0:1` catches up to 21 | 20, 20, 13, 16 | 17.25 | (20+20+15+20)/4 = 18.75 | 1/4 |
| 2 | `w0:1` stalls; b0001 leaves at 2 seconds; b0003 moves to `w0:4` | 0, —, 15, 18 | 11 | (0+15+15)/3 = 10 | 1/3 |

- Perceived TPS = (16 + 17.25 + 11) ÷ 3 = 14.75.
- By region = (16 + 18.75 + 10) ÷ 3 = 14.916667.
- Share of lagging players = (1/2 + 1/4 + 1/3) ÷ 3 = 13/36 = 0.361111. b0002 in bucket 2 is exactly 15, which does not count as lagging.
- `w0:2` in bucket 1 has only 2 seconds and does not qualify; `w0:4` is 45 ÷ 3 = 15, and `w0:5` is 60 ÷ 3 = 20.
- Worst region (with players): the buckets give 12, 15 and 0; median 12, minimum 0.
- Worst region (all): the buckets give 10, 0 and 0; median 0, minimum 0.
- The numbers of qualifying regions per bucket are 3, 4 and 4, with median 4; k = 5 and above are all `null`.

### 02-worst-ranks

| Bucket | TPS of regions with players | TPS of regions without players |
| --- | --- | --- |
| 0 | 2, 4, 6, 8, 10, 20 | 1, 3, 5, 7 |
| 1 | 4, 6, 8, 10, 12, 20 | — |
| 2 | 5, 10, 15, 20 | — |

- `withPlayers`: rank 1 gives 2, 4 and 5, median 4. Rank 5 gives 10 and 12, with no value for bucket 2, median 11. The mean of the worst 5 gives 6 and 8, median 7.
- `all`: rank 1 gives 1, 4 and 5, median 4. Rank 5 gives 5 and 12, median 8.5. The mean of the worst 5 gives 3 and 8, median 5.5. Only bucket 0 has a value for rank 10, and 1/3 is less than half, so it is `null`.
- Perceived TPS = (50/6 + 60/6 + 50/4) ÷ 3 = 185/18 = 10.277778.
- Share of lagging players = (5/6 + 5/6 + 2/4) ÷ 3 = 13/18 = 0.722222.

### 03-separation

In order, `approach` is separated at 128, half separated and half merged at 96, and merged at 80; `retreat` is merged at 96, separated at 112, and separated at 128.

- `approach`: `minSeparatedChunks` 128, `maxMergedChunks` 96.
- `retreat`: `minSeparatedChunks` 112, `maxMergedChunks` 96.

### 04-mspt-and-max-load

- With 5000 mobs, the combined samples of `hotspot` are 100, 150, 200, 250, 300 and 400. P50 is the value at position ⌈3⌉, which is 200, and P95 is the value at position ⌈5.7⌉, which is 400.
- `control` is 10, 20, 30, 40. P50 = 20, P95 = 40.
- The two groups combined have 10 values: P50 is the value at position 5, which is 100, and P95 is the value at position 10, which is 400. `w0:3`, which has no players, has a 999 that is not included.
- `hotspot` runs at 20, 16 and 10 TPS with 1000, 2000 and 5000 mobs, so the answer for threshold 15 is 2000 and the answer for threshold 19.5 is 1000.

### 05-neighbor-and-rigs

The execution order is 80, 128, 48, 96; the calculation sorts by distance.

| Distance | Neighbor TPS | Rigs | Passes |
| --- | --- | --- | --- |
| 128 | 20 | All correct | Yes |
| 96 | 19.6 | All correct | Yes |
| 80 | 20 | A neighbor clock should count 5 times in 100 ticks but counts only 3: `count_mismatch` | No |
| 48 | 10 | The tick total and the count of a neighbor clock are both 0 while the players have 50 ticks: `frozen` | No |

`fullSpeedDistanceChunks` = 96.
