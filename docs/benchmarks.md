# Benchmarks

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](benchmarks.zh-TW.md)

**This page currently shows a trial run made before the official benchmark.** Every scenario ran only once on each server, so do not read anything into differences under 20%. The official benchmark will run every cell at least 5 times and report 95% confidence intervals. Its results will replace the tables here.

## Key points

- With 200 players spread out, Paper drops to 0.7 TPS, while Folia, Canvas and LightCone all reach 19.8.
- With players 64 chunks apart, Folia and Canvas merge everyone into one region and reach only 9.7 and 10.5 TPS. LightCone's regions are smaller, stay separate and keep 20.0.
- With 5,000 mobs within 9×9 chunks, the players in the middle get 18.0 TPS on LightCone, 14.1 on Canvas, 11.8 on Paper and 11.3 on Folia.
- With players spread out, LightCone is behind Canvas in CPU use and time per tick. With 60 players it uses 28% more CPU and its MSPT P95 is 40% higher. With 200 players it uses 18% more CPU.
- With many heavy plugins, LightCone gets about the same TPS as Paper, but the whole server stalls for longer. See [the numbers below](#with-many-heavy-plugins).

## Conditions

- The date was 2026-12-24. The versions were LightCone `0bcdfec`, Paper 26.3-276, Folia 26.3-31 and Canvas 26.3-1063.
- The machine was a dedicated Ryzen 9 7950X (32 threads) running Linux. The server got 28 logical processors, and the other 4 were kept for the simulated players and the measuring tools. The server ran at the lowest priority and without internet access.
- There was one run at a time. The machine also hosts other services, so every run records the CPU used by other programs and is discarded and repeated above a threshold. All 26 runs were valid, no server crashed and no player was disconnected.
- Java 25, G1GC, a 24 GB heap, view distance 7 and simulation distance 4. Folia, Canvas and LightCone each used 12 region threads.
- All four servers were started with `--add-modules=jdk.incubator.vector`, because Canvas needs it to turn on its SIMD optimisations.
- All four servers used the same pre-generated worlds and simulated players. Each run warmed up for 60 to 120 seconds and was then measured for 60 seconds.

## Scenarios

| Scenario | What happens |
| --- | --- |
| Players spread out | Every player has their own plot, 128 or 64 chunks apart, and walks along a square with sides of 12 blocks. The terrain is normal vanilla terrain |
| Players in one place | 60 players share one place, and each walks along a square with sides of 4 blocks |
| Common plugins | The same as players spread out, plus Vault, EssentialsX, LuckPerms, WorldEdit and WorldGuard |
| Many mobs | A flat world with 5,000 villagers, iron golems and husks spread evenly over 9×9 chunks, with cramming damage turned off. 4 players in creative mode stand in the middle and another 4 stand 128 chunks away. Nobody moves |
| Mobs plus contraptions | The same as many mobs, but with only 2,000 of them and with redstone clocks and hoppers nearby. Another 8 players stand 48 or 20 chunks away |

Read the 128-chunk and 64-chunk results together. At 64 chunks, Folia and Canvas merge all players into one region. At 128 chunks, they separate them just as LightCone does. Looking only at the 64-chunk cell would wrongly suggest that LightCone is always faster.

## Metrics

| Metric | Definition |
| --- | --- |
| TPS | Player TPS: the TPS of each player's region, added up and divided by the number of players. The maximum is 20 |
| TPS, lowest 5% | The TPS of every player is calculated every 5 seconds, and the lowest 5% are averaged |
| TPS near the load | Only the players standing in the middle of the mobs |
| MSPT | Milliseconds per tick in regions with players, given as the median (P50), the 95th percentile (P95) and the maximum. Scenarios with many mobs count only the region with the mobs. On Paper the whole server is one region, so this is the time the whole server needs for one tick |
| CPU cores | How many logical processors the server used on average |
| Memory | The heap still in use after a full garbage collection at the end of the run |

The tools also calculate the TPS of the worst region and the share of lagging players (players whose region runs below 15 TPS). The full rules are in the [metrics specification](../benchmark/contract/METRICS.md).

## Results

### 60 players spread out, 128 chunks apart

| Server | TPS | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 9.3 | 9.2 | 104.9 | 123.0 | 158 | 1.15 | 3,070 |
| Folia | 20.0 | 19.8 | 1.7 | 2.8 | 67 | 2.44 | 3,067 |
| Canvas | 20.0 | 20.0 | 1.4 | 2.0 | 52 | 2.01 | 3,151 |
| LightCone | 20.0 | 19.8 | 1.9 | 2.8 | 80 | 2.57 | 2,689 |

### 60 players spread out, 64 chunks apart

| Server | TPS | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 9.5 | 9.2 | 102.8 | 120.2 | 152 | 1.14 | 3,004 |
| Folia | 9.7 | 9.6 | 100.9 | 117.0 | 164 | 1.13 | 2,994 |
| Canvas | 10.5 | 10.0 | 93.6 | 107.4 | 126 | 1.11 | 3,074 |
| LightCone | 20.0 | 19.9 | 1.9 | 3.2 | 37 | 2.52 | 2,652 |

### 200 players spread out, 128 chunks apart

| Server | TPS | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 0.7 | 0.6 | 1,403.5 | 1,709.2 | 1,770 | 1.36 | 9,509 |
| Folia | 19.8 | 19.6 | 1.9 | 2.7 | 93 | 8.65 | 9,592 |
| Canvas | 19.8 | 19.8 | 1.6 | 2.4 | 81 | 7.72 | 9,897 |
| LightCone | 19.8 | 19.6 | 1.9 | 2.9 | 79 | 9.09 | 8,307 |

### 60 players in one place

| Server | TPS | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 20.0 | 20.0 | 6.0 | 10.1 | 56 | 0.71 | 376 |
| Folia | 20.0 | 20.0 | 6.2 | 8.8 | 11 | 0.37 | 374 |
| Canvas | 20.0 | 20.0 | 5.0 | 8.3 | 13 | 0.44 | 392 |
| LightCone | 20.0 | 20.0 | 5.3 | 8.6 | 62 | 0.34 | 318 |

### 5,000 mobs in one place

| Server | TPS | TPS near the load | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 11.8 | 11.8 | 11.4 | 84.0 | 92.2 | 151 | 1.30 | 639 |
| Folia | 15.6 | 11.3 | 11.0 | 88.1 | 95.1 | 139 | 1.33 | 645 |
| Canvas | 17.1 | 14.1 | 14.0 | 70.6 | 75.6 | 139 | 1.40 | 639 |
| LightCone | 19.0 | 18.0 | 17.8 | 55.4 | 58.3 | 120 | 1.62 | 553 |

### Five common plugins, 60 players spread out, 128 chunks apart

| Server | TPS | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 9.1 | 9.0 | 106.9 | 125.1 | 147 | 1.14 | 3,128 |
| LightCone | 20.0 | 19.8 | 1.8 | 2.9 | 91 | 2.52 | 2,745 |

### 2,000 mobs plus redstone and hoppers, other players 48 chunks away

| Server | TPS | TPS near the load | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 20.0 | 20.0 | 20.0 | 28.6 | 32.2 | 85 | 0.74 | 459 |
| Folia | 20.0 | 20.0 | 20.0 | 28.6 | 32.1 | 80 | 0.76 | 458 |
| Canvas | 20.0 | 20.0 | 20.0 | 22.5 | 27.7 | 33 | 0.61 | 459 |
| LightCone | 20.0 | 20.0 | 19.8 | 17.9 | 22.3 | 75 | 0.67 | 402 |

### 2,000 mobs plus redstone and hoppers, other players 20 chunks away

| Server | TPS | TPS near the load | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 20.0 | 20.0 | 20.0 | 27.9 | 31.3 | 87 | 0.71 | 459 |
| Folia | 20.0 | 20.0 | 20.0 | 28.8 | 32.2 | 80 | 0.76 | 458 |
| Canvas | 20.0 | 20.0 | 20.0 | 21.7 | 24.6 | 76 | 0.58 | 459 |
| LightCone | 20.0 | 20.0 | 20.0 | 17.6 | 19.6 | 69 | 0.59 | 402 |

In the two cells with mobs plus contraptions, we checked how often every redstone clock and hopper ran, and all four servers were exactly right. These cells also contain 2,000 mobs, so their MSPT covers more than redstone and hoppers.

The cell with common plugins has no Folia or Canvas, because they refuse to load Vault and EssentialsX. They can load the other three.

With 200 players spread out, Canvas always had fewer entities, about 41,400 compared with about 43,900 on Folia and LightCone. We have not looked into the reason yet. Part of the CPU difference may come from this.

## With many heavy plugins

48 simulated players and 43 plugins, including demanding ones such as LevelledMobs, EliteMobs and BetonQuest. 2 of them fail to load on both servers because the test environment has no internet access, so 41 are enabled. Folia and Canvas enable only WorldEdit and are therefore not listed.

This was measured separately from the trial run above, with the same LightCone version. There were 2 rounds on each of two machines, with both servers running at the same time on the same machine, 60 seconds of warm-up and 300 seconds of measurement. These are the medians of the 4 runs:

| Server | TPS | Longest stall in each run |
| --- | ---: | ---: |
| Paper | 3.3 | 6.9 s |
| LightCone | 3.5 | 15.6 s |

No players were disconnected in these 4 runs. One earlier run was worse: LightCone got only 0.18 TPS, the whole server stalled for about 37 seconds and 7 players were disconnected, while Paper got 5.0 TPS on the same machine. Paper also stalls when it runs long enough. The longest stall we measured there was over 25 seconds, and no players were disconnected.

The stalls happen because synchronous work queued by LevelledMobs piles up and is then done all at once. We are working on a fix. [Section 8.6 of the design](design.md#86-cost) explains why.

## What single features change

| Item | Folia's approach | LightCone |
| --- | ---: | ---: |
| Distance at which two players run separately (view distance 7) | about 91 chunks | about 25 chunks |
| Memory still in use after a full garbage collection, 200 players online | 498 MB | 313 MB |
| Advancement data per player, 200 players online | about 870 KB | about 51 KB |
| 6,144 containers with ordinary items | 39 MB | 25 MB |
| 6,144 containers full of enchanted gear, books and shulker boxes | 630 MB | 125 MB |
| Saving on shutdown with 200 players spread out (8 processors) | about 40 s | about 14 s |
| The same, but killed 5 seconds after the stop command: players already saved | 0 / 200 | 200 / 200 |

The first two memory rows were measured in a flat world with players standing still. Very little is loaded there, so the totals are much smaller than in the trial run above.

In a separate test with a flat world and one player, each tick took about 30% less time with 2,000 mobs. The design explains [how regions are divided](design.md#4-splitting-the-world-into-regions), [large numbers of mobs](design.md#62-large-numbers-of-mobs) and [memory](design.md#9-memory).

## The official benchmark

- One fixed version, at least 5 rounds per cell, with the order of the four servers rotated every round.
- The main metrics are TPS, the lowest 5% of TPS and MSPT P95. A server is called faster or slower only when the confidence interval shows a difference. Otherwise the result is reported as no clear difference. These rules are fixed before the runs start.
- It starts once the plugin backlog problem is fixed, and it will include the set of heavy plugins.
- The scenarios and tools are in [`benchmark/`](../benchmark/contract/README.md). The scripts used for this trial run will be added together with the official results.
