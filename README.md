# LightCone

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](README.zh-TW.md)

A multi-core Minecraft server. It is a fork of [Folia](https://github.com/PaperMC/Folia) 26.3, with all changes kept as patches. The goal is to spread the load of a single server across every CPU core, to limit how much a busy region affects other players, and to run ordinary Paper plugins without changes.

> **Where the ideas come from:** most of the core ideas, including the light cone in the name, come from **廢土貓大 (LogoCat)**, the author of Endrod. This is an unofficial, independent reimplementation based on their public videos and posts. See [Credits](#credits), and [how LightCone compares with Endrod](docs/comparison.md) today.

LightCone is still in development. **Do not use it in production, and do not test it with save files you care about.**

## Performance

The TPS players get, out of 20. Higher is better:

| Scenario | Paper | Folia | Canvas | LightCone |
| --- | ---: | ---: | ---: | ---: |
| 200 players spread out, 128 chunks apart | 0.7 | 19.8 | 19.8 | 19.8 |
| 60 players spread out, 128 chunks apart | 9.3 | 20.0 | 20.0 | 20.0 |
| 60 players spread out, 64 chunks apart | 9.5 | 9.7 | 10.5 | **20.0** |
| 60 players spread out, plus 5 common plugins | 9.1 | refused | refused | **20.0** |
| 60 players in one place | 20.0 | 20.0 | 20.0 | 20.0 |
| 5,000 mobs within 9×9 chunks, players in the middle | 11.8 | 11.3 | 14.1 | **18.0** |
| 5,000 mobs within 9×9 chunks, players far away | 11.8 | 20.0 | 20.0 | 20.0 |
| 48 players, plus 41 plugins, many of them demanding | 3.3 | refused | refused | 3.5 |

Other numbers. Lower is better:

| Item | Paper | Folia | Canvas | LightCone |
| --- | ---: | ---: | ---: | ---: |
| 48 players plus 41 plugins, longest stall of the whole server | **6.9 s** | refused | refused | 15.6 s |
| The region with 5,000 mobs, time per tick | 84.0 ms | 88.1 ms | 70.6 ms | **55.4 ms** |
| 2,000 mobs plus redstone and hoppers, time per tick | 28.6 ms | 28.6 ms | 22.5 ms | **17.9 ms** |
| 200 players spread out, memory after a full garbage collection | 9,509 MB | 9,592 MB | 9,897 MB | 8,307 MB |
| 200 players spread out, CPU cores used | 1.4 | 8.7 | 7.7 | 9.1 |

- **This is a trial run made before the official benchmark.** Every cell ran only once, all on the same Ryzen 9 7950X. Bold means at least 20% better than the runner-up, so do not read anything into smaller differences. Times per tick are medians. The official benchmark will run every cell at least 5 times, and its results will replace these two tables.
- **Where LightCone is behind today:** with demanding plugins, the whole server stalls for longer than Paper. In CPU use and time per tick it is behind Canvas, with 28% more CPU for 60 players spread out and 18% more for 200.
- The two rows with 41 plugins were measured separately: 4 runs on two machines, 5 minutes each, reported as medians.
- "Refused": among the common plugins, Folia and Canvas do not load Vault and EssentialsX. Of the 41 plugins, they only enable WorldEdit.
- With 200 players spread out, Paper uses little CPU because it runs at only 0.7 TPS and gets far less done.

[Benchmarks](docs/benchmarks.md) describes every scenario and lists the full data and conditions.

## Goals

| Goal | How we check it | Today |
| --- | --- | --- |
| Use every core | 200 players spread out keep 20 TPS | 19.8 in the trial run, Paper gets 0.7 |
| A busy region does not slow down the others | With 5,000 mobs in one place, players far away keep 20 TPS | 20.0 in the trial run, Paper gets 11.8 |
| Ordinary Paper plugins just work | Public plugins run the same actions and give the same results as on Paper | 431 of 479 give exactly the same results |
| Support six kinds of plugins | Plugins for Bukkit and Paper, adapted to or written for Folia, and adapted to or written for CanvasMC all load and work | All six kinds load and run, and CanvasMC's own plugin API is provided. Plugins written for Folia have not been tested on their own yet. [Status of each kind](docs/compatibility.md#six-kinds-of-plugins) |
| Keep up with Paper under many heavy plugins | With the same plugins, TPS is not lower than Paper's and stalls are not longer | **Not there yet:** TPS is about the same, but the longest stall was 15.6 s and Paper's was 6.9 s. We are working on it |
| Vanilla mechanics stay the same | The mechanics tests give the same results as Paper | All 190 pass |
| Use less memory than Folia | Less memory in use after a full garbage collection with the same 200 players | 8,307 MB in the trial run, Folia uses 9,592 MB |
| Every change can be turned off | Each one has a setting that goes back to Folia's behaviour | In progress. The ones without a switch are listed in [design, section 12](docs/design.md#12-changes-without-a-switch) |
| Run for a long time | Several days without a crash | Not tested yet. The longest run so far was 3 hours |

The defaults behave like vanilla with every optimisation turned on. The [development plan](docs/plan.md) lists the order of work.

## Plugin compatibility

| Test | Result |
| --- | --- |
| Basic actions with 502 public plugins | Of the 479 we could compare, 431 match Paper exactly, 42 differ for reasons unrelated to compatibility, 5 kick the test players and were not really tested, and 1 had a confirmed problem that is fixed now |
| 174 plugins that affect gameplay, running commands and clicking menus automatically | No crashes and no lost or duplicated items. It found 2 problems on our side, and both are fixed |
| 14 large gameplay plugins, used the way real players would | The only differences from Paper are random results, ordering and one extra message |
| 5 simulated older clients, from 1.8 to 1.21.4 | Logging in, breaking blocks, chests, fighting, teleporting and respawning match Paper |

Most features of these plugins have not been tested. [Plugin compatibility](docs/compatibility.md) has the details and the known problems.

## Features

- Regions are smaller than in Folia: at view distance 7, two players run separately when they are about 25 chunks apart. With this feature turned off, it takes about 91.
- Plugins that do not declare Folia support can be loaded, and they can create, load and unload worlds while the server is running.
- Commands, command blocks, data pack functions, scoreboards and many events that Folia disables work again.
- Fast-moving entities such as arrows and falling blocks can cross region borders.
- When a save file cannot be read, it is not overwritten with empty content.
- `/lightcone` shows the TPS each player actually gets, and `/lightcone plugins` shows how long each plugin made others wait.

See [Features](docs/features.md) for the full list.

## Building

```sh
./gradlew applyAllPatches
./gradlew createPaperclipJar
```

You need Git and JDK 21 or later. The server jar ends up in `lightcone-server/build/libs/`. [Building](docs/building.md) covers the setup on Windows, version numbers and folders. Before you start the server for the first time, you need to read and accept the [Minecraft EULA](https://aka.ms/MinecraftEULA) yourself.

## Documentation

| Document | Contents |
| --- | --- |
| [Benchmarks](docs/benchmarks.md) | Full data, conditions and metrics for every scenario |
| [Plugin compatibility](docs/compatibility.md) | Which plugins were tested, what differs, and known problems |
| [Features](docs/features.md) | Everything that is finished |
| [Configuration](docs/configuration.md) | Every setting in `config/lightcone.yml` |
| [Design](docs/design.md) | How regions, plugins and mob computation work, and the differences from Paper |
| [Comparison with Endrod](docs/comparison.md) | What is done and what is not |
| [Development plan](docs/plan.md) | The phases, and when each one counts as finished |
| [Building](docs/building.md) | Setup, compiling and folders |
| [Credits](docs/credits.md) | The source of each idea, links to the videos and posts, and references |
| [Vanilla mechanics tests](compat/mechanics/README.md) | How contraptions are compared with Paper tick by tick |
| [Plugin API tests](compat/plugin-api/README.md) | How the API is compared with Paper call by call |

## Credits

**Ideas: 廢土貓大 (LogoCat).** They built Endrod for 廢土, a Minecraft server in Taiwan. These ideas come from the [videos](https://www.youtube.com/@LogoCat) and posts they published:

- Add a layer on top of Folia so that unmodified Paper plugins can run.
- The "spacetime light cone" (時空光錐): keep the area each player affects as small as possible, so that regions separate early.
- Split the work inside one region across several cores, and gather the results in order at the end.
- TPS metrics based on what players actually experience.

Our approach is not always the same as theirs. The credits page also lists what we changed after testing. As far as we know, the code of Endrod has not been published. This repository contains none of it, and it is not affiliated with or endorsed by 廢土貓大 or the 廢土 server. Any mistakes here are ours.

We also asked LogoCat. They said that giving the videos to an AI as a prompt can "of course" produce it, and warned us about responsibility, demand and how hard it is to run plugins in parallel. See [what they told us](docs/credits.md#what-they-told-us).

**Code:** built on Folia, Paper and their upstream projects.

## License

The server code keeps Folia's [GPL-3.0](LICENSE). Files from Paper and Folia keep their original copyright notices.

This is not an official Minecraft product. It is not approved by or associated with Mojang or Microsoft.
