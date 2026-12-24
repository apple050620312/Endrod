# LightCone

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](README.zh-TW.md)

A multi-core Minecraft server platform. The goal is to spread the load of a single server across every CPU core, and to limit how much a busy region affects other players.

It is based on [Folia](https://github.com/PaperMC/Folia) 26.3. All changes are kept as patches.

> **Where the ideas come from:** most of the core ideas, including the light cone in the name, come from **廢土貓大 (LogoCat)**, the author of Endrod. This is an unofficial, independent reimplementation based on their public videos and posts. See [Credits](#credits), and [how LightCone compares with Endrod](docs/comparison.md) today.

LightCone is still in development. **Do not use it in production, and do not test it with save files you care about.**

## What works today

- Building, starting, connecting and shutting down cleanly.
- `/lightcone` shows the TPS of the whole server and the TPS each player actually gets. `/lightcone plugins` shows how long each queued plugin ran and how long it made others wait. The output is in Chinese only for now.
- Regions run on three quarters of the available processors by default.
- Regions are smaller than in Folia: only fully loaded chunks affect the size of a region. At view distance 7, two players run separately when they are more than about 25 chunks apart. With this feature turned off, it takes about 91.
- Advancements, recipes and chunk data take less memory than in Folia. In a test with 200 players online, the memory still in use after a full garbage collection dropped from 498 MB to 313 MB. The items in chests, barrels and shulker boxes are decoded only when something uses them, which cut 6,144 containers full of enchanted gear, books and shulker boxes from 630 MB to 125 MB. `/lightcone offline` lists players who left but are still held in memory.
- Inside one region, several threads work out which players can see which entities. The order of events and the packets sent stay the same.
- When many mobs are close together, repeated sensing, target search and block search are skipped, and idle threads compute some of the paths in advance. In a test with a flat world and one player, each tick took about 30% less time with 2,000 mobs. Mobs behave the same, with [one exception](docs/design.md#62-large-numbers-of-mobs).
- Fast-moving entities such as projectiles and falling blocks can cross region borders. Folia stops them at the border.
- Merging and splitting regions does not disturb the order or timing of contraptions. All [190 vanilla mechanics tests](compat/mechanics/README.md) pass.
- The end credits, the bonus chest and pausing an empty server, which Folia disables, work again. Wandering traders, patrols and phantoms are calculated once for the whole world, so players who spread out do not cause more of them to spawn.
- Data shared by the whole world, such as scoreboards, weather and raids, is saved at the autosave interval.
- Respawn, world change, teleport and portal events, which Folia does not fire, are fired again. So are the synchronous login, spawn location and chat events. Plugins can cancel or change them.
- Plugins can add advancements while the server is running, and the progress of online players does not go backwards.
- If saving or disconnecting one player fails, the error is logged and the server keeps running.
- Paper plugins that do not declare Folia support can be loaded too. They take turns: only one plugin's code runs at a time, and when it reads or changes another region, the other regions stop first.
- Vanilla commands, command blocks and data pack functions that Folia disables work again, for example `scoreboard`, `team`, `data`, `function` and `schedule`. Friendly fire, collision and glow colour follow the team settings.
- Plugins can use the scoreboard API, and the locator bar shows players in other regions.
- Plugins can create, load and unload worlds while the server is running, for example multi-world, skyblock and minigame plugins. A plugin that declares support for region threads has to be added to `plugins.queued` first.
- Older clients can join through ViaVersion, ViaBackwards and ViaRewind. We simulated 1.8, 1.12.2, 1.16.5, 1.20.1 and 1.21.4 clients with a protocol translator: logging in, breaking and placing blocks, using chests, fighting, teleporting and respawning gave the same results as on Paper. Real older game clients have not been tested yet.
- When terrain, entities, data shared by the whole world or player data cannot be read, the file on disk is not overwritten with empty content. If a file is damaged so badly that it has to be rewritten, the whole file is backed up first. A player whose data cannot be read is refused instead of joining as a new player.

The configuration file is `config/lightcone.yml`. Every setting is described in [Configuration](docs/configuration.md). Most of them turn off one behavior that differs from Folia, and the ones that affect gameplay can be set per world.

`regions.compact`, `parallel.entity-tracker` and `handoff.enabled` turn off smaller regions, parallel tracking and cross-region movement. `regions.buffer-sections` sets the buffer between regions, the five settings under `entities` and `parallel.pathfinding` turn off the changes to mob computation, and the six settings under `memory` turn off the memory savings one by one. With `plugins.allow-unsupported` turned off, only plugins that declare support are loaded. `plugins.queued` forces the listed plugins to queue. With `worlds.runtime-changes` turned off, worlds cannot be created or unloaded at runtime, as on Folia.

## Current limits

- We compared 502 public plugins with Paper 26.3 line by line, using one set of basic actions: logging in, running commands, breaking and placing blocks, using chests and hoppers, fighting, teleporting, entering the Nether, and dying and respawning. Paper could enable 481 of them in our test environment: 437 gave the same results as Paper and 44 differed. We looked at each of the differences: 39 have causes unrelated to compatibility, such as random results or messages arriving earlier or later, 4 plugins kick test players that have not logged in or lack a client mod, so they were not really tested, and 1 had a confirmed problem that is fixed now (Level = Border could not hurt players in other regions). Most features of these plugins have not been tested.
- We also picked 14 plugins that change gameplay a lot and had four test players in four regions use them the way real players would: land claims and trust (GriefPrevention, ClaimChunk), auctions (auction-house-plugin, AuctionHousePlus), one-block skyblock (AOneBlock), duels (Duels-Optimised), custom blocks and items (CraftEngine), quests (Quests), pets (SimplePets), and RPG and mobs (EliteMobs, ValhallaMMO, AuraSkills, CustomDrops, StackMob). The only differences from Paper were random results, ordering, and one extra message from the duels plugin, which takes its own Folia path. Outside these 14, one more problem is known: some MythicMobs skills aimed at every player in the world only reach players in the same region. Adding `MythicMobs` to `plugins.queued` makes them behave as on Paper.
- We also ran commands and clicked through menus automatically for 174 plugins that affect gameplay, twice on this server and twice on Paper. There was a limit per plugin, so not every command and menu was covered. 168 of them gave complete results; for 145 of these, the test actually reached a command or a menu. 115 of the 168 matched Paper exactly. There were no crashes and no lost or duplicated items in the whole set. The other 53 were checked one by one: 32 differ because of timing, randomness or ordering, 8 matched Paper when run again, and 11 are differences by design. For example, WorldEdit recognises this as a Folia-based server and therefore does not offer `//regen`, and `max-tnt-per-tick` is counted separately in each region, as on Folia, while Paper shares one limit across the whole world. The remaining 2 are problems on our side that we are still fixing: PvPManager may not save player data when the server stops, and IridiumSkyblock creates islands more slowly than on Paper.
- The busier the queued plugins are, the longer the other regions wait and the less several cores help. See [design, section 8.6](docs/design.md#86-cost).
- With many heavy plugins, this is currently slower than Paper. With 48 simulated players and a set of demanding plugins (including LevelledMobs, EliteMobs and BetonQuest), the regions the players were in averaged only 1.4 to 2.1 TPS, while Paper reached 7.4 to 13.3 TPS on the same machines (one run on each of three machines). There is also a problem we are still fixing. In one run with 43 heavy plugins and 48 simulated players, synchronous work queued by LevelledMobs piled up and was then done all at once. The whole server stalled for about 37 seconds and seven players were disconnected. Paper also stalls with the same plugins when it runs long enough. The longest stall we measured there was over 25 seconds, and no players were disconnected. [Section 8.6 of the design](docs/design.md#86-cost) explains why.
- Functional tests run on Linux, but there have been no runs lasting several days, and there are no official performance numbers yet.
- For the other differences from Paper, see [design, section 11](docs/design.md#11-differences-from-paper).

## Goals

- Run regions in parallel and make full use of multiple cores.
- Shrink the area that player activity affects, so a busy region does not slow down nearby players.
- Run Paper plugins that do not declare Folia support.
- Give every change its own switch in the configuration, the way Paper does it. The defaults behave like vanilla with every optimisation turned on.
- Measure every change with a reproducible benchmark.

The design is in [docs/design.md](docs/design.md) and the development order in [docs/plan.md](docs/plan.md).

Whether the behaviour matches Paper is checked by comparing real runs: [vanilla mechanics](compat/mechanics/README.md) and [plugin API](compat/plugin-api/README.md).

## Metrics

| Metric | Definition |
| --- | --- |
| Player TPS | The TPS of each player's region, added up and divided by the number of players |
| Worst-region TPS | The lowest TPS of all regions |
| Share of lagging players | The share of players whose region runs below 15 TPS |

## Building

You need Git and JDK 21 or later. The JDK 25 used for compiling is downloaded automatically. The build applies patches with Git, so set a name and an email in Git first (`git config --global user.name` and `git config --global user.email`).

```sh
./gradlew applyAllPatches
./gradlew createPaperclipJar
```

The server jar ends up in `lightcone-server/build/libs/`. On Windows, run `git config --global core.longpaths true` first.

Plugins see the version as `26.3.build.<number>-alpha`. Set the number with the `BUILD_NUMBER` environment variable. It is 0 when not set.

Before you start the server for the first time, you need to read and accept the [Minecraft EULA](https://aka.ms/MinecraftEULA) yourself.

## Folders

| Path | Contents |
| --- | --- |
| `lightcone-server/` | Server code and patches |
| `lightcone-api/` | API and patches |
| `benchmark/` | Measuring tools and scenarios |
| `compat/` | Tests that compare the behaviour with Paper |
| `tools/` | Development tools |
| `docs/` | Design, configuration, development plan and credits |

## Credits

**Ideas: 廢土貓大 (LogoCat).** They built Endrod for 廢土, a Minecraft server in Taiwan. These ideas come from the [videos](https://www.youtube.com/@LogoCat) and posts they published:

- Add a layer on top of Folia so that unmodified Paper plugins can run.
- The "spacetime light cone" (時空光錐): keep the area each player affects as small as possible, so that regions separate early.
- Split the work inside one region across several cores, and gather the results in order at the end.
- TPS metrics based on what players actually experience.

Our approach is not always the same as theirs. The credits page also lists what we changed after testing. As far as we know, the code of Endrod has not been published. This repository contains none of it, and it is not affiliated with or endorsed by 廢土貓大 or the 廢土 server. Any mistakes here are ours.

We also asked LogoCat. They said that giving the videos to an AI as a prompt can "of course" produce it, and warned us about responsibility, demand and how hard it is to run plugins in parallel. See [what they told us](docs/credits.md#what-they-told-us).

**Code:** built on Folia, Paper and their upstream projects.

[docs/credits.md](docs/credits.md) lists the source of each idea, links to the videos and posts, and the papers and projects we consulted.

## License

The server code keeps Folia's [GPL-3.0](LICENSE). Files from Paper and Folia keep their original copyright notices.

This is not an official Minecraft product. It is not approved by or associated with Mojang or Microsoft.
