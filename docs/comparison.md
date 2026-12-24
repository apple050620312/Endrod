# How LightCone compares with Endrod

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](comparison.zh-TW.md)

Most of the ideas behind LightCone come from Endrod by 廢土貓大 (LogoCat). This page puts the two side by side: what is the same, what is different, and what is still missing.

Last updated: 2026-12-24.

## How to read this page

- **The Endrod column** contains only what LogoCat has said or shown in public. The numbers in parentheses refer to the [list of sources in the credits](credits.md#material-they-published). As far as we know, the source code of Endrod is not public. We have never run it and cannot verify it. The current version may differ from what has been published.
- **The LightCone column** describes what is in this repository today. Work that is finished but not in the repository yet is marked "not merged yet".
- The two have never been compared on the same machine with the same scenario. **Do not use this page to decide which one is faster.**

## Status

| Item | Endrod | LightCone |
| --- | --- | --- |
| In use | Runs the production servers of 廢土 (6) | In development; no production server uses it |
| Base | Folia, own build; 26.2 at the time of the video (2, 4) | Folia 26.3 |
| Scale | Still split into several server processes (4, 7) | The goal is one server process that keeps many cores busy, without splitting players across servers |
| Source code | Not public | Public, GPL-3.0 |

## Light cones and regions

| Item | Endrod | LightCone |
| --- | --- | --- |
| How large a region is | Looks at the fastest object in a chunk. It only expands when that object moves more than 16 blocks per tick, and never past the edge of the loaded area (4) | Fully loaded chunks plus a fixed buffer of 2 chunks. Speed is ignored |
| When regions join | When the loaded areas of two players overlap. The goal is one spacetime per player (4) | At view distance 7, when two players are within about 25 chunks. Folia, the base, needs about 91 |
| Variable size | Still being simulated at the time of the video (4) | Not done; planned as an [experiment in phase 3](plan.md#phase-3-relaxing-limits-and-long-term-verification) |
| Very fast objects | Uses the highest speed to work out where the object will be in the next tick (4) | Hands the object over to the other region when it reaches the border, and loads the chunks it needs on the way |

Speed is ignored because an object at rest can be pushed within the same tick, and its current speed does not show that. The cost is that regions are larger than the ones LogoCat describes. See [section 4 of the design](design.md#4-splitting-the-world-into-regions).

## Parallel work inside one region

| Item | Endrod | LightCone |
| --- | --- | --- |
| Work spread over several cores | Collision, target search and pathfinding of mobs (2, 5) | Entity tracking, which finds out which players can see which entities, and part of pathfinding. Collision and target search only avoid repeated work. We built and measured a version that spreads them over several cores, but it was not faster, so we did not adopt it ([design, section 6.2](design.md#62-large-numbers-of-mobs)) |
| Order of results | Collected at the end so that contraptions stay reproducible (5). Differences within 50 ms are tolerated by default (2) | Other threads only read. The region thread applies the results in vanilla order, so the outcome is the same as without parallel work |

## Plugins

| Item | Endrod | LightCone |
| --- | --- | --- |
| Unmodified Paper plugins | Can be loaded. In the July video, 21 of 33 plugins were enabled, which LogoCat put down to it being a development build (2). A screenshot in the community post shows 23 plugins, all enabled (5) | Can be loaded. We compared the basic actions of 502 public plugins: Paper could enable 481 of them in our test environment, of which 437 gave the same results as Paper and 44 differed. Of those that differed, 1 had a confirmed problem, which is fixed now. Most of their features have not been tested |
| How plugins are kept apart | All plugins are expanded and analysed at the first start. What can run in parallel does, and the rest is queued (4, 8) | Plugins that do not declare Folia support are queued: only one of them runs at a time, and other regions pause before it touches them. Plugins that declare support run directly |
| Do plugins get faster? | The goal is to let plugins use several cores as well (4) | No. Queueing only aims for the same results as Paper. Running plugins in parallel is an [experiment in phase 3](plan.md#phase-3-relaxing-limits-and-long-term-verification) |

LightCone queues plugins because, in our tests, static analysis could not prove that any of 849 event handlers is safe to run in parallel. LogoCat explained that their own plugins are fixed, so the analysis only has to be done once, and that it does not converge when ordinary users install any plugin they like (8). LightCone has to support the second case. The details of the analysis are not public, so our result does not mean that Endrod has the same limit.

## Other topics

| Item | Endrod and other projects by LogoCat | LightCone |
| --- | --- | --- |
| Assigning CPUs by load | Yes, by calling the operating system directly (6) | Not done |
| Parsing containers only when they are read | Yes, LazyContainerAgent (1, 7) | Yes. The items in chests, barrels and shulker boxes are kept compressed and decoded on first use |
| Less memory for advancements and recipes | Yes, BetterRecipeMemory (3, 7) | Yes. Triggers are shared by all players, and a player's own progress is only created when it is needed. Together with the other memory savings, 200 players online take 185 MB less |
| A chunk that failed to load does not overwrite good data | Yes, ChunkGuardAgent (7) | Yes, and entities, data shared by the whole world and player data are covered too |
| Data shared between servers | Yes, such as payments between servers (4) | No. The goal is a single server process, which does not need it |
| Player-weighted TPS and similar metrics | Yes, with published charts of the production servers (6) | The same metrics are defined, but there are no official performance numbers yet |

## What comes next, in order

1. Fix the remaining differences between plugins on LightCone and on Paper.
2. Make the light cone variable in size.
3. Assign cores by load.
4. Run a proper performance comparison with Paper, Folia and Canvas on the same machine.

If something here is wrong, please open an issue and we will correct it.
