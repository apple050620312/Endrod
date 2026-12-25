# Benchmarks

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](benchmarks.zh-TW.md)

These are the results from 2026-12-25. The four servers took turns on the same machine, with 5 runs per cell. The numbers after ± and in square brackets are 95% confidence intervals. LightCone was at version `b35ab53`, and later versions have not been measured yet.

## Key points

- With 200 players spread out, Paper drops to 0.7 TPS, while Folia, Canvas and LightCone all reach 19.8.
- With players 64 chunks apart, Folia and Canvas merge everyone into one region and reach only 9.7 and 10.2 TPS. LightCone's regions are smaller, stay separate and keep 20.0.
- With 5,000 mobs within 9×9 chunks, the players in the middle get 18.0 TPS on LightCone, 14.2 on Canvas, 11.9 on Paper and 11.4 on Folia.
- With players spread out, LightCone is behind Canvas in CPU use and time per tick. With 60 players it uses 28% more CPU and its MSPT P95 is 46% higher. With 200 players it uses 13% more CPU and its MSPT P95 is 15% higher. With 200 players its MSPT P95 is also 7% higher than Folia's.
- With 48 players and 41 plugins, many of them demanding, LightCone gets 8.0 TPS and Paper 3.3, and the whole server stalls for a much shorter time. See [the numbers below](#with-many-heavy-plugins).

## Conditions

- The date was 2026-12-25. The versions were LightCone `b35ab53`, Paper 26.3-276, Folia 26.3-31 and Canvas 26.3-1063.
- The machine was a dedicated Ryzen 9 7950X (32 threads) running Linux. The server got 28 logical processors, and the other 4 were kept for the simulated players and the measuring tools. The server ran at the lowest priority and without internet access.
- There was one run at a time. The machine also hosts other services, so every run records the CPU used by other programs and is discarded and repeated above a threshold. All 130 runs were valid, no server crashed and no player was disconnected. With 200 players spread out, Paper was still not stable at the end of the warm-up in 1 run, which is included.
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

| Server | Runs | Failed | TPS | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 5 | 0 | 9.3 ± 0.2 | 9.0 ± 0.3 | 105.4 ± 1.8 | 125.2 ± 4.0 | 166 ± 17 | 1.15 ± 0.01 | 3,066 ± 4 |
| Folia | 5 | 0 | 20.0 ± 0.0 | 19.8 ± 0.1 | 1.8 ± 0.0 | 2.8 ± 0.1 | 64 ± 5 | 2.48 ± 0.07 | 3,069 ± 5 |
| Canvas | 5 | 0 | 20.0 ± 0.0 | 20.0 ± 0.1 | 1.4 ± 0.0 | 2.0 ± 0.0 | 55 ± 11 | 1.99 ± 0.03 | 3,155 ± 5 |
| LightCone | 5 | 0 | 20.0 ± 0.0 | 19.8 ± 0.0 | 1.9 ± 0.0 | 2.9 ± 0.1 | 83 ± 6 | 2.55 ± 0.03 | 2,686 ± 7 |

- LightCone compared with Paper: TPS +10.72 ± 0.16 (better); MSPT P95 0.023× [0.022, 0.024] (better); CPU 2.22× [2.21, 2.24]
- LightCone compared with Folia: TPS -0.01 ± 0.01 (no clear difference); MSPT P95 1.04× [0.98, 1.10] (no clear difference); CPU 1.03× [1.00, 1.05]
- LightCone compared with Canvas: TPS -0.02 ± 0.01 (worse); MSPT P95 1.46× [1.42, 1.50] (worse); CPU 1.28× [1.25, 1.31]

### 60 players spread out, 64 chunks apart

| Server | Runs | Failed | TPS | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 5 | 0 | 9.5 ± 0.1 | 9.0 ± 0.6 | 103.0 ± 1.2 | 121.2 ± 3.5 | 162 ± 12 | 1.15 ± 0.01 | 3,005 ± 5 |
| Folia | 5 | 0 | 9.7 ± 0.1 | 9.2 ± 0.6 | 100.9 ± 0.8 | 117.4 ± 3.4 | 167 ± 15 | 1.14 ± 0.01 | 3,000 ± 6 |
| Canvas | 5 | 0 | 10.2 ± 0.2 | 9.1 ± 0.1 | 95.0 ± 1.2 | 112.1 ± 2.3 | 153 ± 9 | 1.11 ± 0.01 | 3,074 ± 9 |
| LightCone | 5 | 0 | 20.0 ± 0.0 | 19.8 ± 0.1 | 1.9 ± 0.0 | 3.5 ± 0.3 | 73 ± 29 | 2.56 ± 0.04 | 2,651 ± 4 |

- LightCone compared with Paper: TPS +10.50 ± 0.14 (better); MSPT P95 0.028× [0.027, 0.03] (better); CPU 2.22× [2.18, 2.26]
- LightCone compared with Folia: TPS +10.29 ± 0.08 (better); MSPT P95 0.029× [0.027, 0.032] (better); CPU 2.25× [2.19, 2.30]
- LightCone compared with Canvas: TPS +9.74 ± 0.15 (better); MSPT P95 0.031× [0.029, 0.033] (better); CPU 2.30× [2.28, 2.33]

### 200 players spread out, 128 chunks apart

| Server | Runs | Failed | TPS | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 5 | 0 | 0.7 ± 0.1 | 0.5 ± 0.1 | 1,516.0 ± 148.9 | 1,860.7 ± 246.7 | 1,917 ± 245 | 1.35 ± 0.03 | 9,516 ± 32 |
| Folia | 5 | 0 | 19.8 ± 0.0 | 19.5 ± 0.1 | 1.9 ± 0.0 | 2.7 ± 0.1 | 96 ± 7 | 8.75 ± 0.30 | 9,605 ± 8 |
| Canvas | 5 | 0 | 19.8 ± 0.0 | 19.7 ± 0.1 | 1.6 ± 0.0 | 2.6 ± 0.0 | 95 ± 14 | 8.17 ± 0.09 | 9,894 ± 19 |
| LightCone | 5 | 0 | 19.8 ± 0.0 | 19.6 ± 0.1 | 1.9 ± 0.1 | 2.9 ± 0.1 | 100 ± 20 | 9.26 ± 0.27 | 8,320 ± 11 |

- LightCone compared with Paper: TPS +19.15 ± 0.10 (better); MSPT P95 0.0016× [0.0013, 0.0019] (better); CPU 6.87× [6.77, 6.98]
- LightCone compared with Folia: TPS +0.01 ± 0.04 (no clear difference); MSPT P95 1.07× [1.01, 1.13] (worse); CPU 1.06× [1.00, 1.12]
- LightCone compared with Canvas: TPS -0.04 ± 0.02 (worse); MSPT P95 1.15× [1.12, 1.17] (worse); CPU 1.13× [1.11, 1.16]

### 60 players in one place

| Server | Runs | Failed | TPS | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 5 | 0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 5.7 ± 0.2 | 9.5 ± 1.0 | 31 ± 29 | 0.69 ± 0.03 | 376 ± 1 |
| Folia | 5 | 0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 6.3 ± 0.7 | 9.2 ± 1.5 | 13 ± 2 | 0.38 ± 0.01 | 372 ± 1 |
| Canvas | 5 | 0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 5.1 ± 0.3 | 8.8 ± 0.3 | 13 ± 1 | 0.45 ± 0.01 | 392 ± 1 |
| LightCone | 5 | 0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 5.1 ± 0.2 | 8.5 ± 0.8 | 38 ± 30 | 0.34 ± 0.02 | 318 ± 1 |

- LightCone compared with Paper: TPS +0.00 ± 0.00 (no clear difference); MSPT P95 0.89× [0.77, 1.04] (no clear difference); CPU 0.49× [0.46, 0.53]
- LightCone compared with Folia: TPS +0.00 ± 0.00 (no clear difference); MSPT P95 0.93× [0.80, 1.09] (no clear difference); CPU 0.89× [0.85, 0.93]
- LightCone compared with Canvas: TPS +0.00 ± 0.00 (no clear difference); MSPT P95 0.97× [0.87, 1.08] (no clear difference); CPU 0.75× [0.70, 0.80]

### 5,000 mobs in one place

| Server | Runs | Failed | TPS | TPS near the load | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 5 | 0 | 11.9 ± 0.0 | 11.9 ± 0.0 | 11.6 ± 0.1 | 83.5 ± 0.4 | 89.6 ± 0.5 | 151 ± 4 | 1.28 ± 0.01 | 641 ± 2 |
| Folia | 5 | 0 | 15.7 ± 0.1 | 11.4 ± 0.2 | 11.2 ± 0.2 | 87.0 ± 1.7 | 93.2 ± 1.7 | 162 ± 9 | 1.33 ± 0.01 | 640 ± 1 |
| Canvas | 5 | 0 | 17.1 ± 0.1 | 14.2 ± 0.1 | 14.0 ± 0.2 | 70.4 ± 0.7 | 75.2 ± 0.7 | 139 ± 2 | 1.36 ± 0.03 | 636 ± 2 |
| LightCone | 5 | 0 | 19.0 ± 0.0 | 18.0 ± 0.1 | 17.8 ± 0.2 | 55.1 ± 0.3 | 58.2 ± 0.4 | 120 ± 4 | 1.57 ± 0.02 | 555 ± 1 |

- LightCone compared with Paper: TPS near the load +6.14 ± 0.07 (better); MSPT P95 0.65× [0.65, 0.65] (better); CPU 1.23× [1.22, 1.25]
- LightCone compared with Folia: TPS near the load +6.60 ± 0.21 (better); MSPT P95 0.62× [0.61, 0.64] (better); CPU 1.19× [1.17, 1.21]
- LightCone compared with Canvas: TPS near the load +3.88 ± 0.22 (better); MSPT P95 0.77× [0.77, 0.78] (better); CPU 1.16× [1.12, 1.19]

### Five common plugins, 60 players spread out, 128 chunks apart

| Server | Runs | Failed | TPS | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 5 | 0 | 9.2 ± 0.1 | 9.0 ± 0.0 | 106.3 ± 1.3 | 124.8 ± 1.4 | 173 ± 28 | 1.15 ± 0.01 | 3,123 ± 5 |
| LightCone | 5 | 0 | 20.0 ± 0.0 | 19.8 ± 0.1 | 1.9 ± 0.1 | 3.0 ± 0.2 | 83 ± 35 | 2.54 ± 0.07 | 2,744 ± 3 |

- LightCone compared with Paper: TPS +10.76 ± 0.12 (better); MSPT P95 0.024× [0.023, 0.025] (better); CPU 2.21× [2.16, 2.26]

### 2,000 mobs plus redstone and hoppers, other players 48 chunks away

| Server | Runs | Failed | TPS | TPS near the load | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 5 | 0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 27.8 ± 0.6 | 31.4 ± 0.7 | 87 ± 6 | 0.72 ± 0.02 | 459 ± 2 |
| Folia | 5 | 0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 28.6 ± 0.8 | 32.6 ± 1.7 | 84 ± 6 | 0.77 ± 0.03 | 457 ± 1 |
| Canvas | 5 | 0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 22.9 ± 0.4 | 28.2 ± 0.6 | 88 ± 5 | 0.62 ± 0.01 | 459 ± 1 |
| LightCone | 5 | 0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 19.9 ± 0.1 | 18.1 ± 0.5 | 22.2 ± 0.6 | 75 ± 3 | 0.64 ± 0.02 | 404 ± 2 |

- LightCone compared with Paper: TPS near the load +0.00 ± 0.00 (better); MSPT P95 0.71× [0.68, 0.74] (better); CPU 0.89× [0.85, 0.93]
- LightCone compared with Folia: TPS near the load +0.00 ± 0.00 (no clear difference); MSPT P95 0.68× [0.66, 0.71] (better); CPU 0.83× [0.80, 0.86]
- LightCone compared with Canvas: TPS near the load +0.00 ± 0.00 (no clear difference); MSPT P95 0.79× [0.77, 0.81] (better); CPU 1.03× [0.99, 1.07]

### 2,000 mobs plus redstone and hoppers, other players 20 chunks away

| Server | Runs | Failed | TPS | TPS near the load | TPS, lowest 5% | MSPT P50 | MSPT P95 | MSPT max | CPU cores | Memory (MB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Paper | 5 | 0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 19.9 ± 0.1 | 27.3 ± 1.0 | 30.7 ± 1.2 | 83 ± 4 | 0.70 ± 0.03 | 459 ± 2 |
| Folia | 5 | 0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 28.5 ± 0.4 | 32.0 ± 0.3 | 84 ± 4 | 0.76 ± 0.01 | 457 ± 1 |
| Canvas | 5 | 0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 21.6 ± 0.2 | 24.5 ± 0.3 | 78 ± 3 | 0.58 ± 0.01 | 459 ± 1 |
| LightCone | 5 | 0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 20.0 ± 0.0 | 17.7 ± 0.4 | 19.6 ± 0.5 | 73 ± 4 | 0.59 ± 0.03 | 404 ± 2 |

- LightCone compared with Paper: TPS near the load +0.00 ± 0.01 (no clear difference); MSPT P95 0.64× [0.61, 0.67] (better); CPU 0.84× [0.78, 0.89]
- LightCone compared with Folia: TPS near the load +0.00 ± 0.00 (no clear difference); MSPT P95 0.61× [0.60, 0.63] (better); CPU 0.78× [0.74, 0.81]
- LightCone compared with Canvas: TPS near the load +0.00 ± 0.00 (no clear difference); MSPT P95 0.80× [0.77, 0.82] (better); CPU 1.02× [0.96, 1.09]

In the two cells with mobs plus contraptions, we checked how often every redstone clock and hopper ran, and all four servers were exactly right. These cells also contain 2,000 mobs, so their MSPT covers more than redstone and hoppers.

The cell with common plugins has no Folia or Canvas, because they refuse to load Vault and EssentialsX. They can load the other three.

With 200 players spread out, Canvas always had fewer entities, about 41,500 compared with about 44,300 on Folia and LightCone. We have not looked into the reason yet. Part of the CPU difference may come from this.

## With many heavy plugins

48 simulated players and 43 plugins, including demanding ones such as LevelledMobs, EliteMobs and BetonQuest. 2 of them fail to load on both servers because the test environment has no internet access, so 41 are enabled. Folia and Canvas enable only WorldEdit and are therefore not listed.

This was measured separately from the results above, with the same LightCone version. There were 2 rounds on each of two machines, with both servers running at the same time on the same machine, 60 seconds of warm-up and 300 seconds of measurement. These are the medians of the 4 runs:

| Server | TPS | Longest stall in each run |
| --- | ---: | ---: |
| Paper | 3.3 | 15.0 s |
| LightCone | 8.0 | 0.8 s |

No players were disconnected in LightCone's 4 runs, and its longest stall was 2.7 seconds. In one run Paper stalled for about 33 seconds and all 48 simulated players timed out. With plugins this heavy, both servers stay far below 20 TPS.

Under the same conditions, an earlier version (`0bcdfec`) got 3.5 TPS, and the longest stall in each run was 15.6 seconds. Synchronous work queued by LevelledMobs piled up and was then done all at once. It is now done in batches, and every region gets to finish a tick first. [Section 8.6 of the design](design.md#86-cost) explains how.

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

The first two memory rows were measured in a flat world with players standing still. Very little is loaded there, so the totals are much smaller than above.

In a separate test with a flat world and one player, each tick took about 30% less time with 2,000 mobs. The design explains [how regions are divided](design.md#4-splitting-the-world-into-regions), [large numbers of mobs](design.md#62-large-numbers-of-mobs) and [memory](design.md#9-memory).

## How we decide what is faster

- One fixed version, 5 rounds per cell, with the order of the four servers rotated every round.
- The main metrics are TPS, the lowest 5% of TPS and MSPT P95. A server is called faster or slower only when the confidence interval shows a difference. Otherwise the result is reported as no clear difference. These rules are fixed before the runs start.
- The scenarios and tools are in [`benchmark/`](../benchmark/contract/README.md). The scripts that ran and summarised every run are in `benchmark/matrix/`.
