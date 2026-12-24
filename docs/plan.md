# Development plan

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](plan.zh-TW.md)

The design is in [design.md](design.md). This document describes the phases, when each phase counts as complete, and how several people can develop at the same time without getting in each other's way.

## 1. Phases

### Phase 0: build and baseline

| Work | Done when |
| --- | --- |
| Build skeleton | A clean clone can apply the patches, compile and produce a runnable jar |
| Benchmark tools | Comparing a version with itself shows no difference |
| Baseline numbers | There are results for Paper, Folia and Canvas in the same scenarios |

### Phase 1: core changes that do not depend on each other

| Code | Work | Main scope | Done when |
| --- | --- | --- | --- |
| 1A | Monitoring | `lightcone.metrics` | Player TPS matches the value measured independently by the benchmark plugin; the memory used by each region's records is fixed and does not grow with run time |
| 1B | Region splitting | `lightcone.region`, the regionizer, the life cycle of holders | At view distance 7, the separation distance matches the design; random tests never break R1–R5; the number of items and entities does not change |
| 1C | Plugin token and exclusive access | `lightcone.plugin`, event and scheduler entry points | The total of all money transfers and the total number of items in remote trades do not change; random cross-region tests have no deadlock; EssentialsX and Vault can be loaded and complete basic operations |
| 1D | Parallel work inside a region: entity tracking | `lightcone.parallel`, `lightcone.tracker` | 1 thread and several threads produce the same tracking relations and packet contents; a single region can carry more entities |
| 1E | Memory | `lightcone.memory` | Heap dumps before and after show a clear difference, and behaviour does not change |

### Phase 2: built on phase 1

| Work | Requires |
| --- | --- |
| Handoff of fast entities across regions | 1B |
| Synchronous teleports, scoreboards, creating and unloading worlds at runtime | 1C |
| Faster mob AI (pushing, sensing, targeting, pathfinding, line of sight). Repeated work is removed and part of pathfinding runs in parallel. Running pushing, sensing and targeting in parallel was not faster, so that was not adopted ([design 6.2](design.md#62-large-numbers-of-mobs)) | 1D |
| Faster handling of the other items that most often fill a tick, such as hoppers, random ticks, natural spawning and dropped items | Measure their share on Linux first |
| Assigning threads by load | 1A |
| Shrinking the buffer | 1B passes the long-running tests. Done; the default is 2 chunks ([design 4.5](design.md#45-buffer-and-grid)) |

**Current order**: first finish what Endrod already has: the plugin compatibility layer, a light cone of variable size, and assigning cores by load. The other items that often fill a tick, and the remaining small differences from vanilla behaviour, come after that. Every optimisation has to give exactly the same results as upstream, only faster. We do not use approaches that change behaviour, such as checking less often or applying results later.

### Phase 3: relaxing limits and long-term verification

- Static analysis of plugin handlers: reports only, nothing is approved automatically. A person reviews the reports and approves handlers one by one.
- Running ordinary plugins in parallel (experiment): first try letting plugins that are unrelated to each other queue separately, then approve handlers that have been reviewed. Queueing everything stays the default. A step is only adopted if it passes the conservation checks and is measurably faster.
- Making the size of the light cone variable (experiment): when splitting the world, leave out the outer ring of chunks that are loaded but not ticking, so regions can get closer wherever nothing is moving. LogoCat explained in a video that, in theory, something that does not move needs no width. This first requires two regions to be able to show the same chunks.
- Core pinning and NUMA on Linux.
- Running for several days without a break, and upgrading to new Minecraft versions.

Every change that differs from Folia must have a switch in the configuration, the way Paper does it. Turning it off goes back to what Folia does. Fixes that restore vanilla behaviour, and optimisations that give the same results as vanilla, are on by default. Options that move away from vanilla behaviour are off by default. A few changes cannot be turned off, because two threads could then modify the same data at the same time. Those are listed, with the reason, in [section 12 of the design](design.md#12-changes-without-a-switch). Some changes do not have a switch yet; we are going through them and adding the missing ones.

## 2. Levels of verification

From fast to slow. A change does not move on to the next level until it passes the previous one.

1. **Compiling and unit tests**: all logic that does not need a server is written in plain Java.
2. **Model tests**: the regionizer, the token and the worker pool are compared with an independent reference model using random operations. Every failure can be reproduced from its seed.
3. **Seeded faults**: remove or break a key check on purpose and confirm that the tests catch it. If they do not, add tests first.
4. **Same results**: with a fixed seed and fixed input, compare the results of 1 thread with those of several threads.
5. **Conservation checks**: under frequent merging, splitting, teleporting and saving, there must be no more and no fewer items and entities. After the server stops, an independent tool scans the save files.
6. **Performance**: compare versions in pairs, using the scenarios in `benchmark/`. Versions that fail the correctness checks are not compared.
7. **Independent review**: people who did not take part in the implementation look specifically for data races, deadlocks and item duplication.

A performance change that brings no repeatable improvement in its target scenario is not merged.

### What has to be verified on Linux

The development machine runs Windows, and production is expected to run Linux. The items in the right column below either cannot be tested on Windows, or give numbers there that do not represent production. Until something has been verified on Linux, it must not be turned on by default or described as supported.

| Item | Can be verified on Windows | Must be verified on Linux |
| --- | --- | --- |
| Correctness | All logic, conservation checks and seeded faults | Long runs. Threads switch at different moments, so some data races may only appear on Linux |
| Performance | Comparing pairs on the same machine | Published numbers, and how many players one machine can carry |
| Core pinning | The assignment algorithm, and the logic that removes pinning automatically | The pinning itself. On Linux, new threads inherit the mask and `availableProcessors()` shrinks with it. Neither happens on Windows |
| Containers and cpusets | Nothing | The number of threads and the range of pinning when the available processors are limited |
| Time spent waiting for the CPU | Testing the parser with made-up data | Reading `schedstat` from `/proc` |
| Multiple CCDs, P/E cores, NUMA | The development machine has no such hardware | Needs the matching hardware |
| Networking | NIO | The effect of merging packets under epoll |
| Saving | Consistency after a normal stop and after a forced kill | Testing again on the file system used in production |

Core pinning is only considered as a default if it beats "no pinning, with the scheduler alone assigning the work". The comparison must include at least: no pinning, pinning whole physical cores, and pinning single logical processors.

## 3. Rules for developing at the same time

### File scope

- Our own code goes into `lightcone-server/src/main/java/lightcone/<module>/`. Each piece of work only changes its own module.
- When changing files from Minecraft, Paper or Folia, add only a single line that calls our code where possible, and keep the logic in our own modules.
- When two pieces of work need to change the same file, each change must be able to apply on its own. If they cannot be separated, merge one of them first.
- The person in charge of integration decides the names of configuration keys, commands and permission nodes.

### Patches

- Each piece of work is a series of consecutive feature patches. The message explains the reason, what changed and how to turn it off.
- When porting code from another project, keep the original author, source and license in the patch.
- Each piece of work is developed in its own worktree and handed over as patches. The integrator applies them in a fixed order, rebuilds and runs all tests.
- Do not commit Mojang code or decompiled output.

### Order

1A and 1E are low risk and are merged first. 1B, 1C and 1D are developed separately. Each is merged only after passing verification levels 1–5, one at a time, and the conservation checks are run again after every merge.
