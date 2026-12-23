# Vanilla mechanics difference tests

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](README.zh-TW.md)

The same contraptions run once each on unmodified Paper, unmodified Folia and LightCone, and are compared tick by tick. The question to answer is: does cutting the world into several regions that compute at the same time change vanilla mechanics?

The expected results (`expected/`) are what Paper 26.3 actually produced, and they are written only when at least three runs agree completely. For the scenarios, see [SCENARIOS.md](SCENARIOS.md).

## Usage

You need JDK 25, Python 3.12 or newer, and a prepared test server folder. The server settings must be the same as when the expected results were generated: superflat world, `gamemode=creative`, `online-mode=false`, `view-distance=7`, `simulation-distance=4`, `difficulty=normal`, and defaults for everything else.

```
# Compile. The classpath is the Paper API and its dependencies; you can give jars or the whole libraries folder
python run.py build --classpath <server>/libraries --jdk <JDK> --output <output>/LightConeMechanics.jar

# Run and compare. launch is a command that starts the server, connects 30 bots, waits for `全部情境結束` ("all scenarios finished") on the console and then shuts down cleanly; it takes about 2 minutes
python run.py run --server <server> --jar <output>/LightConeMechanics.jar --fresh-world --launch "<command>"

# Only compare existing results
python run.py compare <server>/plugins/LightConeMechanics/out
```

- You can use `benchmark/loadgen` for the bots, with the movement mode `stand`. The bots only need to be able to log in and accept teleports; the plugin arranges their positions.
- `--fresh-world` deletes `world*` in the server folder. Use it only on a folder dedicated to testing.
- `--only <prefix>` runs only some of the scenarios.
- The same plugin also runs on Folia. Only differences that appear on LightCone alone are caused by LightCone; those that Folia also has are inherent limits of regionized execution.
- Exit code 0 means everything is the same; 1 means there are differences or some scenario did not finish.

To update the expected results: run `run --no-compare --save <folder>` on Paper three or more times, then run `python run.py accept <folder> <folder> <folder>`. Nothing is written if anything disagrees anywhere.

## Record format

Each scenario has one file, which records only what changed:

```
# scene repeater_clock EXACT
0 b[5,0,5] redstone_wire[east=side,north=none,power=0,south=side,west=none]
2 b[5,0,4] redstone_block
= name value       the final result; timing is not compared
# note text        not compared, for example merge and split counts and average duration
# fail reason      an error the plugin found itself, for example the item total changed or a contraption did not move
# end 200          the last tick. Without this line the run did not finish
```

Each line is the tick, the name and the value, in that order. The comparison program points out the first tick that differs, and what differs within that tick.

## Reading the results

The last line gives the number passed and the total for each category. When everything is the same it is:

```
EXACT 通過 62/62；LOAD_EDGE 通過 3/3；OUTCOME 通過 8/8；REGION 通過 112/112；STAT 通過 5/5
```

(`通過` means "passed".)

- `不同  <情境>：第一個不同在第 N 個 tick` (meaning "scenario X differs: the first difference is at tick N"): the left side is the expected result and the right side is this run's result. `（沒有變化）` ("no change") means there is no record for that tick.
- `沒有紀錄` ("no record"): the scenario did not finish or was not run; it always counts as a failure.
- `機關沒有動作` ("the contraption did not move"): the number of changes is below what the scenario requires; it always counts as a failure.
- The merge and split counts after `region.clock.*` must be greater than 0 for the REGION results to mean anything. Paper has no regions, so its count is always 0.

## Scenarios with randomness

Each region uses its own random sequence, so step-by-step equality is impossible and only averages are compared. The limit is 4.5 standard deviations, and the standard deviation also includes the sampling error of the expected results themselves:

| Scenario | Basis of the standard deviation |
| --- | --- |
| `drops` | Binomial distribution, 20,000 trials per block type |
| `crops` | The stage number of each plant is a count of independent growth events, so the variance does not exceed the mean; 160 plants per field |
| `spawner` | At most 4 spawn together each time, so the variance does not exceed 4 times the mean |
| `natural_spawn` | Earlier and later times affect each other and there is no simple theoretical value. The larger of 35% and the limit from the measured standard deviation is used, so only clear differences can be caught |

## Known differences

The differences below appear on unmodified Folia and are inherent limits of regionized execution. LightCone must pass all of them; if LightCone shows these differences, the fixes to execution order or period timing have stopped working:

| Scenario | Difference | Cause |
| --- | --- | --- |
| `sculk`, `sculk_calibrated` | Triggers 1 tick late | Selecting a vibration reads the whole world's time, which another thread advances and which is not in step with the region |
| `region.daylight_phase` | After a merge, the timing of the update that happens every 20 ticks shifts | The update times are computed from the region's time, and after a merge another region's time is used |
| `region.entity_order`, `region.tnt` | The execution order of entities within the same tick changes | On a split, the execution list is rebuilt from the "all entities" list, and the two lists may be in different orders |

The last two rows depend on when the merges and splits happen: the failing plots may differ from run to run, and `region.tnt` may also not appear at all in a whole round.

In 1 of 6 runs of `portals.edge` on Folia, there was one extra item (all eight groups of items had arrived). It was a `crimson_roots` item that dropped naturally in the Nether and has nothing to do with the teleport.

## Confirming that the tests catch errors

`run --sabotage <scenario>=<mode>` deliberately breaks the given scenario, and the comparison must fail:

| Mode | Effect |
| --- | --- |
| `late` | Later actions happen one tick late |
| `idle` | No action is performed |
| `dup`, `lose` | One item more or one item fewer |
| `nudge` | Adds one millionth to the speed of the first entity |
| `skip` | Skips recording one tick partway, the same as if the contraption had run one extra time |
| `stop` | Never ends |
