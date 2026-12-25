# Credits and sources

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](credits.zh-TW.md)

This page lists where the ideas, the code and the reference material behind this project come from.

## 1. Ideas: 廢土貓大 (LogoCat)

廢土貓大 (LogoCat) is the author of Endrod, a multi-core platform built for 廢土, a Minecraft server in Taiwan. This project takes its goal and most of its core ideas from the material they published. Its name comes from one of those ideas, the spacetime light cone (時空光錐).

- This is an independent reimplementation based only on public material.
- It contains no code from Endrod. As far as we know, that code has not been published.
- It is not affiliated with or endorsed by 廢土貓大 or the 廢土 server. Any mistakes here are ours.

The term "light cone" is borrowed from physics. Nothing travels faster than light, so an event can only affect what lies inside its light cone. Wikipedia explains it under [Light cone](https://en.wikipedia.org/wiki/Light_cone).

### What they told us

In December 2026 we asked 廢土貓大 on Discord about the ideas and the published technical details of Endrod (8). They said that giving the videos to an AI as a prompt can "of course" (當然可以) produce it, and gave us some advice:

- **Responsibility**: they advise hosting companies against offering a platform like this. Whoever offers it is responsible, and it gets very troublesome when someone loses their map.
- **Demand**: most servers do not have enough players to need several cores. It is only worth it when there is a real need for computing power, for example with more than a hundred players.
- **Parallel plugins**: to run plugins in parallel and still accept Paper plugins as they are, every situation of every plugin has to be expanded at the first start, with something like a compiler that works out how the features affect each other. Their own plugins are fixed, so they only do this once. When ordinary users install any plugin they like, this does not converge.
- **Cost of the analysis**: as they remember it, 3 minutes at full speed, and later 40 seconds for some projects. They noted that the numbers may be wrong. The expansion is stored on disk so that it does not use up all the memory.
- **Safety**: someone who knows how the analysis works could write a plugin that makes it hang while its files keep growing, so it belongs in a sandbox.

### Which idea became what

The numbers in the second column refer to the list of material below.

| Idea from 廢土貓大 | Source | What this project does with it |
| --- | --- | --- |
| Start from Folia and add a compatibility layer, so that unmodified Paper plugins can run | 4, 5 | Same goal and same base. Ordinary plugins can be loaded, and some differences still have to be fixed. See [design, section 8](design.md#8-plugin-compatibility-layer) |
| Take plugins apart at startup, run the safe parts in parallel and queue the rest | 4, 8 | We only use the queue for now. In our tests, static analysis could not prove any of 849 event handlers safe, so nothing is made parallel automatically. We plan to experiment with this later. See [phase 3 of the plan](plan.md#phase-3-relaxing-limits-and-long-term-verification) |
| The "spacetime light cone" (時空光錐): keep the area a player affects as small as possible, and let regions run on their own once they no longer affect each other | 4, 6 | Same goal, different rule. We use the fully loaded chunks plus a fixed buffer, not the speed of objects, because an object can speed up within the same tick. See [design, section 4](design.md#4-splitting-the-world-into-regions). A cone of variable size is listed in [phase 3 of the plan](plan.md#phase-3-relaxing-limits-and-long-term-verification) |
| Split the mob work inside one region across cores, and gather the results in order at the end so that contraptions stay reproducible | 2, 5 | Entity tracking and part of pathfinding work this way: other threads only read, and the region thread applies the results in vanilla order. Target search only avoids repeated work. A version spread over several cores was measured and was not faster, so it was not adopted. See [design, section 6](design.md#6-parallel-work-inside-one-region) |
| Call the operating system directly to give the heaviest groups of regions their own CPU | 6 | Not implemented. In our tests, pinning made things slower when the cores had other work, so the design keeps it optional and only for Linux. See [design, section 7](design.md#7-scheduling) |
| Decode the contents of a container only when something reads them | 1, 7 | The items in chests, barrels and shulker boxes are kept compressed and decoded on first use. See [design, section 9](design.md#9-memory) |
| Do not create a progress object for every recipe advancement of every player | 3, 7 | All players share one set of triggers, and progress without display information is only created when it is needed. The order of saving and granting stays the same. See [design, section 9](design.md#9-memory) |
| A chunk that failed to load must never overwrite the good data on disk | 7 | The problem and the incident reports come from ChunkGuardAgent. The method differs: ChunkGuardAgent infers the failure from the content about to be saved, while we mark the data at the moment loading fails and never write it back, and back up a region file before rewriting its header. Entities, data shared by the whole world and player data are handled the same way |
| Judge a server by perceived TPS (the average over players), the TPS of the worst region and the share of players below 15 TPS | 6 | These are our main metrics. See [METRICS.md](../benchmark/contract/METRICS.md) |

### Material they published

| No. | Material | Date |
| --- | --- | --- |
| 1 | Video [我的老天 ... Minecraft「讀取一個方塊」呼叫了200層函數 ...](https://www.youtube.com/watch?v=eZEZo0sE1L4), about decoding containers only when needed | 2026-06-24 |
| 2 | Video [賣3億份 ... 擺爛3億份的 ... 超棒單核心遊戲](https://www.youtube.com/watch?v=-PRQorq73lg), about Paper, Folia and splitting one region across cores | 2026-07-03 |
| 3 | Video [記憶體超貴 ... 然而 ... 麥塊不在乎](https://www.youtube.com/watch?v=Yq11o3csuhU), about the memory used by recipe advancements | 2026-07-13 |
| 4 | Video [賣3億份 ... 卻用古典物理框架 ... 那可不行](https://www.youtube.com/watch?v=cxt_CNjBGo4), about converting plugins and the spacetime light cone | 2026-11-17 |
| 5 | [Community post introducing EndRod](https://www.youtube.com/post/Ugkx5_-AS-NKZ1NXV27XquhRrVip4P7PAtr-) | About July 2026 |
| 6 | Announcement to the 廢土 community about Endrod, with charts of server metrics | About November 2026 |
| 7 | [GitHub account kuohsuanlo](https://github.com/kuohsuanlo): [LazyContainerAgent](https://github.com/kuohsuanlo/LazyContainerAgent), [BetterRecipeMemory-Datapack](https://github.com/kuohsuanlo/BetterRecipeMemory-Datapack), [ChunkGuardAgent](https://github.com/kuohsuanlo/ChunkGuardAgent) and [PlaceRevertDropFix](https://github.com/kuohsuanlo/PlaceRevertDropFix) | 2026 |
| 8 | Reply to our question on Discord | December 2026 |

The videos and posts are on the [廢土貓大 LogoCat](https://www.youtube.com/@LogoCat) channel. The website of the server is [mcfallout.net](https://www.mcfallout.net/).

When we read these repositories, only PlaceRevertDropFix had a license (MIT). We read all of them to understand the ideas and copied no code. This repository does not include any of the videos, posts, charts or transcripts.

## 2. Code this project is built on

| Project | How it is used | License |
| --- | --- | --- |
| [Folia](https://github.com/PaperMC/Folia) | The base of the server: regions and their scheduling | GPL-3.0 |
| [Paper](https://github.com/PaperMC/Paper) | Upstream of Folia, and the plugin API | GPL-3.0, parts under MIT |
| [Moonrise](https://github.com/Tuinity/Moonrise) and [ConcurrentUtil](https://github.com/Spottedleaf/ConcurrentUtil) | The chunk system and concurrent data structures inside Paper and Folia | GPL-3.0 |
| [Canvas](https://github.com/CraftCanvasMC/Canvas) | The plugin API classes in `io.canvasmc.canvas` and the matching methods of `Server`, `World` and `OfflinePlayer`. The server side is our own code | GPL-3.0 |
| Spigot, CraftBukkit and Bukkit | Upstream of Paper | See the license notes in the Paper repository |

Building uses Gradle and [paperweight](https://github.com/PaperMC/paperweight). Tests and measuring tools use JUnit, Gson and `jsonschema`.

Minecraft belongs to Mojang and Microsoft. This repository contains no complete Minecraft source files, only the lines around our changes that a patch needs.

## 3. Projects we compared with

We read these projects to compare approaches. No code was taken from them.

- The server side of [Canvas](https://github.com/CraftCanvasMC/Canvas), which is also one of the servers in our benchmark. Its plugin API is listed in section 2. `network.filter-velocity` follows its list of entities that still need velocity packets, and `travel.loading-screen` works the way it does there.
- [Purpur](https://github.com/PurpurMC/Purpur): the rule used by `network.lenient-keepalive` comes from its alternative keepalive.
- [ShreddedPaper](https://github.com/MultiPaper/ShreddedPaper), [Luminol](https://github.com/Luminol-Custom-Archived/Luminol) and [Leaf](https://github.com/Winds-Studio/Leaf).
- [Async](https://github.com/AxalotLDev/Async), [C2ME](https://github.com/RelativityMC/C2ME-fabric), [MCMTFabric](https://github.com/himekifee/MCMTFabric), [JMT-MCMT](https://github.com/jediminer543/JMT-MCMT) and [DimensionalThreading](https://github.com/WearBlackAllDay/DimensionalThreading).

## 4. Papers and documentation

We read these while choosing the design.

**Parallel worlds and ordering**

- [Behavioral Simulations in MapReduce](https://arxiv.org/abs/1005.3773) (2010)
- [Scalability for Virtual Worlds](https://typeset.io/pdf/scalability-for-virtual-worlds-1kty6ebvet.pdf) (2009)
- [Internally deterministic parallel algorithms can be fast](https://jshun.csail.mit.edu/determ.pdf) (2012)
- [Block-STM: Scaling Blockchain Execution by Turning Ordering Curse to a Performance Blessing](https://arxiv.org/abs/2203.06871) (2022)
- [AI Metropolis: Scaling Large Language Model-based Multi-Agent Simulation with Out-of-order Execution](https://arxiv.org/abs/2411.03519) (2024)
- [An efficient synchronization mechanism for mirrored game architectures](https://www.eecg.utoronto.ca/~ashvin/courses/ece1746/2003/reading/cronin-netgames02.pdf) (2002)
- Box2D: [Simulation Islands](https://box2d.org/posts/2023/10/simulation-islands/) and [Determinism](https://box2d.org/posts/2024/08/determinism/)

**Measuring Minecraft servers**

- [Meterstick: Benchmarking Performance Variability in Cloud and Self-hosted Minecraft-like Games](https://arxiv.org/abs/2112.06963) (2021)

**Plugin analysis and locks**

- [Tai-e: A Static Analysis Framework for Java by Harnessing the Best Designs of Classics](https://arxiv.org/abs/2208.00337) (2022)
- [Taming reflection](https://bodden.de/?p=968) (2011)
- [Inferring locks for atomic sections](https://www.microsoft.com/en-us/research/wp-content/uploads/2016/12/pldi08_li.pdf) (2008)

**Threads and CPU cores**

- [Exploring multi-threaded Java application performance on multicore hardware](https://soft.vub.ac.be/~jsartor/researchDocs/OOPSLA2012multicore-camera.pdf) (2012)
- [Characterizing and optimizing hotspot parallel garbage collection on multicore systems](https://ranger.uta.edu/~jrao/papers/EuroSys18.pdf) (2018)
- LMAX: [Reducing system jitter](https://technology.lmax.com/posts/reducing-system-jitter/)
- Linux: [sched(7)](https://man7.org/linux/man-pages/man7/sched.7.html), [CPU isolation](https://docs.kernel.org/admin-guide/cpu-isolation.html) and [cgroup v2](https://docs.kernel.org/admin-guide/cgroup-v2.html)
- Windows: [CPU Sets](https://learn.microsoft.com/windows/win32/procthread/cpu-sets)

**Server documentation**

- Folia: [region logic](https://docs.papermc.io/folia/reference/region-logic), [overview](https://docs.papermc.io/folia/reference/overview) and [FAQ](https://docs.papermc.io/folia/faq/)
- Canvas: [affinity scheduler](https://docs.canvasmc.io/canvas/scheduler/affinity)

## 5. Something missing or wrong?

If an idea or a source is missing here, or is described incorrectly, please open an issue and we will fix it.
