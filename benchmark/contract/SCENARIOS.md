# Scenario definitions

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](SCENARIOS.zh-TW.md)

The parameter file of each scenario is `scenarios/<id>.default.json`; its format is in `schemas/scenario-<id>.schema.json`. Ids that are reserved but not yet defined: `S1a`, `S3b`, `S4`, `S5`, `S6`, `S7`.

## 1. Common rules

### Distance settings

| `profile` | View distance | Simulation distance | Purpose |
| --- | --- | --- | --- |
| `D7-4` | 7 | 4 | Main setting; every scenario must run it |
| `D7-3` | 7 | 3 | To observe the effect of simulation distance. S2 and S3 must change `spreadChunks` to 7, and S3 and S8 must change `towardOtherChunks` to 2 |
| `D10-4` | 10 | 4 | To observe the effect of view distance |

The server's view distance and simulation distance, and the view distance sent by the bots, must all equal the values here.

### Coordinates

- The world is the vanilla default superflat terrain, with grass at y = −61 and no generated structures; `build` fails if this is not the case. The two player groups are placed along the X axis. The center chunk of the first group is `(offsetChunks, 0)`, and that of the second is `(offsetChunks + distance, 0)`. The distance is `separationChunks` or `controlSeparationChunks`, depending on the scenario.
- `offsetChunks` changes where the players are relative to the 16-chunk grid lines. The same distance can give different results at different offsets, so they are tested separately.
- Player i of a group stands within the center chunk at `x = chunk start + 4 + 2 × (i mod 4)`, `z = chunk start + 4 + 2 × ⌊i ÷ 4⌋`, on the ground.
- Players are numbered consecutively in the order of `groups`. For example, `machine` in S3 is `b0000`–`b0003` and `neighbor` is `b0004`–`b0011`.

### World and players

- Time and weather are fixed; natural spawning, random ticks, block destruction by mobs and fire spread are disabled.
- `bench-scenario` cancels every mob spawn it did not trigger itself, and also cancels item despawning.
- Test mobs are persistent and invulnerable; they do not despawn, die or breed, and they keep their AI.
- Players are invulnerable. `creative` is used to keep mobs from chasing players; S8 uses `survival`, because in `creative` an item picked up with a full inventory disappears.
- `seed` decides the initial positions and order of the mobs. The server's internal randomness is not controlled, so only the starting point can be reproduced.

### Distributing mob counts

Each kind in `entityMix` first takes `⌊total × weightPct ÷ 100⌋`, and the remainder all goes to the first kind. Mobs are spread evenly over a square of chunks centered on the group with side length `spreadChunks`, surrounded by a wall that mobs cannot get over.

When `villagersPerPoiSet` is n, one set of bed and workstation is placed for every n villagers, rounding up; 0 means none are placed. The golden world places them according to the largest villager count of all steps.

### Server settings

All arms must write out the same values explicitly and must not rely on each server's defaults:

| Setting | Value |
| --- | --- |
| `online-mode` / listen address | `false` / bound only to `127.0.0.1` |
| `network-compression-threshold` | `-1` |
| `sync-chunk-writes` | `false`. Synchronous writes let disk speed affect the results, and stopping the server may also exceed the time limit |
| Built-in spark: `spark.enabled` in `paper-global.yml` | `false`. It samples in the background, and each server supports it to a different degree |
| Hopper transfer interval / amount per transfer | 8 ticks / 1 item |
| Hopper move events | Enabled |
| `entity-activation-range` for animals, monsters, villagers | 32 |
| `entity-activation-range` for misc | 16 |
| `max-entity-collisions` | 8 |
| Delayed unloading of player chunks | 10 s |
| Entity cramming limit | `maxEntityCramming`; 0 for S1b and S8 |

If `paper-global.yml` does not set `spark.enabled`, spark is treated as not disabled. The runner checks `sync-chunk-writes` and `spark.enabled` before starting and does not run if they do not meet the requirement.

The number of region tick threads is recorded in `server.tickThreads` in `run.json`; it must be set explicitly, not left on automatic.

### Check items

| Name | `expected` / `actual` | Before measuring | After measuring |
| --- | --- | --- | --- |
| `structure_hash` | Hash string | All | — |
| `player_count` | Number of players | All | All |
| `positions` | Number of players within 2 blocks of their intended position. When the movement mode is `square`, the nearest point on the square path is used | All | — |
| `entity_count` | Number of mobs. S2 and S3 allow a relative error of `entityCountTolerance`; S8 requires equality | S2, S3, S8 | S2, S3 |
| `groups_separate` | `true` / whether the two groups are in different regions | S2, S8 | — |
| `rigs_running` | Number of rigs / number of rigs that have started running | S3, S8 | — |

On a server without regions, the `pass` of `groups_separate` is `null`. S8 does not check the mob count after measuring: a wrong count must be judged a failure by the verifier and must not turn into an invalid run.

## 2. S1b: minimum separation distance

**Goal**: how far apart two groups of players have to be before they are in different regions.

- Two groups of 4 players stand still. Each group has `entitiesPerGroup` mobs within the 5×5 chunks around it, with no wall.
- `groupA` stays fixed and each step teleports `groupB`; the mobs of `groupB` are removed and spawned again at the new position.
- `approach` runs first (from far to near, to find the merge distance), then `retreat` (from near to far, to find the separation distance). `retreat` starts from the last step of `approach`.
- `variants` provides three values of `offsetChunks`. Results for different offsets are reported separately, not averaged.

**Result**: `derived.separation`. When the groups are still merged at the farthest distance, the result is `null`, which means the ladder does not reach far enough, not 0.

This scenario answers only the region separation distance and cannot be used to claim a TPS improvement.

## 3. S2: single hotspot

**Goal**: how much one region can take when many mobs are concentrated, and whether distant players are affected.

- The 4 `hotspot` players stand in the middle of the mob crowd; the 4 `control` players are `controlSeparationChunks` away, with no mobs around.
- Each step tops up the mobs to `entityCount`, keeping those that already exist.
- `hotspot` is not required to correspond to a single region: splitting the hotspot to process it in parallel is also a reasonable improvement.

**Result**: `derived.maxEntityCount`, plus `groups.hotspot` and `groups.control` of each step.

For a formal comparison (`full`), reduce `steps` to one level chosen in advance and change `measureSeconds` to 300. This is a different parameter set and must not be merged with the results of the ladder test.

## 4. S3: neighbor interference

**Goal**: how far from a heavily loaded machine an ordinary player has to be to stay at full speed, with nearby rigs still working correctly.

- The 4 `machine` players stand in the middle of `machineEntityCount` mobs, laid out like the S2 hotspot; the 8 `neighbor` players stand `separationChunks` away, with no mobs around.
- The machine does not move, and each step teleports `neighbor`.
- `stepOrder` is `shuffled`: the runner shuffles once with `comparison.seed`, writes the result to `comparison.stepOrder`, and all runs share it. Any shuffling method is allowed; the written order is what counts.
- Each of the two groups has its own set of counting rigs (section 6). The golden world contains the rigs needed for all distances, and only the set for the current step is counted.

**Result**: `derived.fullSpeedDistanceChunks`. A distance that meets the TPS target but has a wrong count does not pass. On a server without regions it is usually `null`.

## 5. S8: correctness

**Goal**: items, mobs and redstone timing remain correct after forced merges and splits. It only judges pass or fail, not speed.

- `siteA` and `siteB` have 4 players each, `separationChunks` apart, standing still the whole time. Each site has one set of counting rigs and `trackedMobs.perSite` mobs, confined by a wall to 5×5 chunks.
- Player i of `shuttle` alternates between two positions: in the apart phase they stand at the center of `siteA`; in the bridging phase they are teleported `bridgeOffsetsChunks[i]` chunks from `siteA` toward `siteB`, which makes the two sites merge.
- Starting at `measureStartT`, "apart for `apartSeconds` seconds → bridging for `bridgeSeconds` seconds" repeats until the window ends.
- Each `shuttle` player starts with `stacksPerPlayer` stacks of `itemDrop.item`, with `stackCount` items per stack. Every `everySeconds` seconds they drop a whole stack, and then pick it up again naturally. In the apart phase `shuttle` players stand together with the `siteA` players, so a dropped item can be picked up only by its owner. A player with no items is skipped.
- The plugin performs the teleports; they do not rely on bots walking.
- After measuring, item dropping stops and the server is then stopped normally.

**`manifest.json`**: written before `step_ready`. `trackedItems` is the total number the plugin put into the world: hopper items = number of rigs × `hopperItemsPerRig`, and dropped-and-picked-up items = number of `shuttle` players × `stacksPerPlayer` × `stackCount`. These two kinds of items must not exist anywhere else in the world. `trackedEntities` lists the UUID of every mob, excluding players and dropped items.

**verifier**: scans the save files offline after the server has stopped normally, and does not use counts taken while it was running. For how it judges, see section 6 of [METRICS.md](METRICS.md).

## 6. Counting rigs

Each set in `rigs` contains `clocksPerSite` clocks and `hoppersPerSite` hopper loops.

- **Position**: `towardOtherChunks` chunks from the group's center toward the other group, all within the same chunk, `offsetYBlocks` blocks above the ground where mobs cannot reach. The intent is to place them facing the other group while still within simulation distance.
- **Clock**: produces exactly one rising edge every `clockPeriodTicks` ticks. A repeater loop is recommended. `count` is the number of times a designated output point goes from unpowered to powered.
- **Hopper loop**: two hoppers facing each other, with items going back and forth between them and never running out. At the start, `hopperItemsPerRig` of `hopperItem` are put in; the two hoppers have 10 slots in total, and 1 slot must be left empty for items to move, so the limit is 9 stacks (576 items when a stack holds 64). `count` is the number of items moved out of one designated hopper, normally 1 every 8 ticks.
- **`ticks`**: incremented by 1 every tick by a region scheduler at the rig's location. It must keep accumulating after regions merge or split, and must not be reset to zero.
- Counting starts at the first tick with `t ≥ measureStartT` and ends at the first tick with `t ≥` the window end.
- `rigId` is `<kind>-<group name>-<two-digit number>`, for example `clock-siteA-03`. One line is written per rig per step, even if it did not move.

The scenario plugin must first pass these counts on a server without regions. If it does not pass there, the fault is in the rig, not in the server under test.
