# Plugin compatibility

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](compatibility.zh-TW.md)

Paper plugins that do not declare support for region threads can be loaded without changes. They take turns, and only one plugin's code runs at a time. [Section 8 of the design](design.md#8-plugin-compatibility-layer) explains how.

To check compatibility, we run the same plugin on LightCone and on Paper 26.3 and compare the results. The numbers below only cover the actions we tested. Most features of these plugins have not been tested.

## Six kinds of plugins

The goal is to support all six kinds below.

| Kind | Today | How it runs |
| --- | --- | --- |
| Bukkit plugins | Work | Take turns |
| Paper plugins | Work | Take turns |
| Plugins adapted to Folia | Work | Directly in each region, except a few that [queue by default](#plugins-that-queue-automatically) |
| Plugins written for Folia | Folia's API is all there, but we have not tested this kind on its own yet | Directly in each region |
| Plugins adapted to CanvasMC | Work | Directly in each region |
| Plugins written for CanvasMC | Work, [5 of them tried out](#canvasmcs-plugin-api) | Directly in each region |

The tests below compare with Paper. About a third of the public plugins we tested are marked as supporting Folia.

## CanvasMC's plugin API

With `plugins.canvas-api` on, which is the default, LightCone provides CanvasMC's own plugin API, and plugins marked `canvas-supported: true` run directly in each region. It covers:

- Events for teleports, portals, respawns, the end credits, saving a player and unloading a world. What can be cancelled or changed is the same as on CanvasMC.
- Reading and changing the tick rate of a single region, pausing or sprinting a region, and letting a plugin keep its own data in each region.
- Unloading a world without stopping yourself first, scheduling cleanup by location while the server stops, and looking up the respawn point of an offline player.

The classes in `simd`, which speed up map colour conversion, are not provided. They need an extra startup option, and we found no public plugin that uses them.

We put 5 public plugins on CanvasMC 26.3-1063 and on LightCone, did the same things on both and compared the results:

| Plugin | What we did | Result |
| --- | --- | --- |
| Skyllia (with WorldEdit) | Created an island, set and used its home and warp, died and respawned on it, changed its biome, visited the nether island, deleted it and created another | Same |
| TelentityX | Teleported far away and to another world while riding a horse, carrying or leading an animal, or with a wolf | Same |
| TownyFlight (with Towny) | Flew in our own town, left it, changed worlds, died and respawned, deleted the town | Same |
| PetalAntiFreecam (with packetevents) | Teleported above and below the height where blocks are hidden, far away and to another world, reloaded the settings | Same |
| CanvasRespawnFix (with EssentialsX) | Died and respawned at the spawn point set in EssentialsX | Works on LightCone. CanvasMC does not load EssentialsX, so there is nothing to compare with |

Differences from CanvasMC that a plugin may run into:

- Plugins that only know Paper also receive the Paper event for the same teleport, portal or respawn. A plugin that listens to both kinds only gets CanvasMC's and is not notified twice.
- An event handler may teleport the same entity again. CanvasMC throws an exception.
- The event after a respawn carries the position where the player really respawned, and the event after a teleport carries the direction the entity faced before it. CanvasMC gives the position before the change and the direction afterwards.
- When a plugin changes the respawn position of a player who uses a respawn anchor, the anchor gets its charge back.
- All regions stop for a moment while a world is unloaded. Do not wait on a region thread for the global thread to create or unload a world, because the two wait for each other. LightCone usually gives up after about a second and explains why. If a plugin that takes turns keeps accessing other regions at the same time, the wait lasts until the plugin's own time limit, and other regions stop during that time as well.
- The lowest tick rate of a region is 1. CanvasMC goes down to 0.01.

## Coming from CanvasMC

Replace the jar and keep the same server folder. Worlds and player data do not need to be converted, and CanvasMC's configuration files are only read, never changed. Stop the server and make a backup first.

- On CanvasMC, plugins that declare support for region threads do not receive Paper's events for teleports, world changes, respawns and portals, and command blocks and data pack functions do nothing. This stays the same by default after you switch, so that parts of a plugin that have never run do not suddenly start running.
- Players always respawn in the main world after death and keep their ability to fly, an open screen is closed when they teleport to a distant place, and anyone looking at the inventory of a player or entity has that screen closed before it teleports, also the same as before.
- Regions are the same size as on CanvasMC (`regions.compact`). When a plugin that declares support for region threads reads or changes another region directly, it gets an exception, also as before (`plugins.borrow-regions`).
- Commands sent by the console or by a plugin, such as giving items to a player, teleporting one or changing a scoreboard, do not stop the other regions (`commands.wait-for-targets`). A plugin that declares support for region threads gets an exception when it calls `BukkitScheduler` (`plugins.legacy-scheduler`), and firing an event that no plugin listens to on the wrong thread does nothing (`events.check-unheard`). All of this is the same as before.
- While a plugin creates a world, the other regions keep running, the same as before (`worlds.stop-to-create`). Once you install a plugin that has to queue, all regions stop while a world is being created.
- How often special mobs such as the wandering trader appear, the mob caps and the range at which mobs despawn are still worked out per region, the same as before (`special-mobs-per-world`, `mob-cap-whole-world` and `mob-despawn-whole-world` under `world-settings`).
- All of these are `auto` in the [configuration](configuration.md), and the console lists them at startup. To get the vanilla or Paper behaviour instead, set them to `true`. If an earlier LightCone has already run in the folder, its configuration file says `true`, which counts as your own choice; the console lists these entries too. Change them to `auto` to match CanvasMC.
- Once you know that your plugins work, you can set `regions.compact` to `true` to use LightCone's smaller regions, so that players who are spread out are more likely to run on different cores. Two places that shared a region on CanvasMC can then be in different regions. When a plugin reads or changes the other place directly, the other regions stop for a moment so that it can finish, which is slower if many plugins do this often.
- When a plugin reads a block such as a chest or a sign with `getState()`, CanvasMC gives it the block's own data in the world by default, while Paper gives it a copy. When the folder has `config/canvas-server.yml`, LightCone follows its setting.
- CanvasMC saves ender pearls that are still flying in a separate file. LightCone reads it, and then keeps the pearls in the player's save file, as in vanilla. CanvasMC reads that file too, so pearls survive the switch in both directions.
- `threaded-regions.scheduler: AFFINITY` in `paper-global.yml` can stay. LightCone does not have that scheduler, uses its own instead and says so in the console. Player input and region tasks are still processed between two ticks instead of waiting for the next one (`regions.tasks-between-ticks`).
- The lenient connection check (`networking.purpur-alternative-keepalive`), the reduced velocity packets (`networking.filter-velocity-packet`) and the loading screen during teleports (`display-world-load-screen-for-cross-region-transfers`) follow your CanvasMC settings.
- View and simulation distances that you set for single worlds with CanvasMC's command are used. Worlds with a number in `spigot.yml` follow `spigot.yml`. CanvasMC does not read these values there, so the console tells you when the two differ.
- If barrels or ender chests are set to more than 3 rows, LightCone refuses to start and changes no files, because the items in the extra rows would be lost. Take those items out on CanvasMC and set the containers back to 3 rows before you switch.
- Other options without a counterpart are listed one by one in the console at startup if you changed them.

If you may want to switch back, note that CanvasMC stores an extra field in every world. When it is missing, CanvasMC resets the spawn point and difficulty of that world:

- Keep `config/canvas-server.yml`. LightCone adds the field to new worlds only when it sees this file.
- Older versions of LightCone, without the `compat.canvas-data` setting, lose the field. Before switching back, load every world they opened with a current version and stop the server normally once.

## Basic actions with 502 public plugins

The actions compared line by line are logging in, running commands, breaking and placing blocks, using chests and hoppers, fighting, teleporting, entering the Nether, and dying and respawning.

| Result | Plugins |
| --- | ---: |
| Exactly the same as on Paper | 431 |
| Different for reasons unrelated to compatibility, such as random results, messages arriving earlier or later, or a displayed time | 42 |
| Kicks test players that have not logged in or lack a client mod, so not really tested | 5 |
| Confirmed problem on our side, fixed now | 1 |
| No result to compare | 2 |
| Not enabled by Paper in our test environment | 21 |

- The fixed one is Level = Border, which could not hurt players in other regions.
- Of the two with no result, one did not finish, and the other (VzBackpack) does not understand the version string of our test environment. It can be enabled with the release jar.

## 174 plugins that affect gameplay

We ran commands and clicked through menus automatically, twice on LightCone and twice on Paper. There was a limit per plugin, so not every command and menu was covered.

- 168 of them gave complete results; for 145 of these, the test actually reached a command or a menu.
- There were no crashes and no lost or duplicated items in the whole set.
- 115 of the 168 matched Paper exactly. The other 53 were checked one by one: 32 differ because of timing, randomness or ordering, 8 matched Paper when run again, 11 are differences by design, and 2 were problems on our side that are fixed now: PvPManager could fail to save player data when the server stopped, and IridiumSkyblock created islands much more slowly than on Paper.

An example of a difference by design: `max-tnt-per-tick` is counted separately in each region, as on Folia, while Paper shares one limit across the whole world. Three of the 11, WorldEdit, Towny and SellGUI, differed because they recognised this as a Folia-based server. They now [queue by default](#plugins-that-queue-automatically) and match Paper.

## 14 large gameplay plugins

Four test players in four regions used them the way real players would:

| Gameplay | Plugins |
| --- | --- |
| Land claims and trust | GriefPrevention, ClaimChunk |
| Auctions | auction-house-plugin, AuctionHousePlus |
| One-block skyblock | AOneBlock |
| Duels | Duels-Optimised |
| Custom blocks and items | CraftEngine |
| Quests | Quests |
| Pets | SimplePets |
| RPG and mobs | EliteMobs, ValhallaMMO, AuraSkills, CustomDrops, StackMob |

The only differences from Paper were random results, ordering, and one extra message from the duels plugin, which takes its own Folia path.

## Loading and unloading plugins without a restart

We tested PlugManX 3.2.1. The results of `list`, `info`, `lookup`, `usage`, `deps`, `load`, `unload`, `reload`, `enable`, `disable`, `restart`, `dump`, `check`, `reloadconfig` and `reloadmode` were the same as on Paper. The plugins we loaded and unloaded were Chunky, EssentialsX, WorldEdit, WorldGuard, VaultUnlocked and GSit. Jars added after the server had started could be loaded too.

The test environment has no network, so two things are still unconfirmed:

- `check` asks outside websites for new versions, and both servers answered that they could not find any.
- LuckPerms downloads libraries when it starts. It failed to start on both servers, so we have not tested reloading it while it works normally.

## Older clients

Older clients can join through ViaVersion, ViaBackwards and ViaRewind. We simulated 1.8, 1.12.2, 1.16.5, 1.20.1 and 1.21.4 clients with a protocol translator: logging in, breaking and placing blocks, using chests, fighting, teleporting and respawning gave the same results as on Paper. Real older game clients have not been tested yet.

## Plugins that queue automatically

Some plugins declare support for region threads but do less, or fail, when they run directly. The 8 we have found so far queue by default and then match Paper:

| Plugin | When it runs directly |
| --- | --- |
| ArmorStandEditor | Locked armor stands are not marked with a glow colour |
| ClearLag++ | Chunks cannot be unloaded, neither with the command nor automatically |
| DeluxeHub | Vanish and hiding players have no effect on players in other regions |
| GSit | Fails when players in several regions change pose at the same time, and can then no longer be reloaded or disabled |
| MythicMobs | Some skills aimed at every player in the world only reach players in the same region |
| SellGUI | The settings cannot be reloaded with the command |
| Towny | The permission menu cannot add players |
| WorldEdit | Editing blocks in other regions has no effect, and it cannot regenerate terrain or remove entities |

The console lists them at startup. `plugins.queue-known` turns this off completely, and `plugins.native` makes single plugins run directly again. It is off by default when you come from CanvasMC.

The cost is that other regions wait while these plugins work. When WorldEdit changed about one million blocks at once, the other regions stopped for about 2.6 seconds, close to Paper. Running it directly avoids that, but then it cannot edit other regions. Other plugins may have the same problem.

## Known problems

- **Many heavy plugins still make the server lag.** With 48 simulated players and 41 plugins it runs at 8.0 TPS, compared with 3.3 on Paper. When a plugin queues too many synchronous tasks at once, they are done in batches and only that plugin falls behind. A single long task cannot be split, so every region waits for it. See [Benchmarks](benchmarks.md#with-many-heavy-plugins) for the numbers.
- The busier the queued plugins are, the longer the other regions wait and the less several cores help. See [design, section 8.6](design.md#86-cost).
- LightCone already does what Folia For All and UniversalFolia do, so you can remove them. Leaving Folia For All in place does not stop the server.
- A plugin that replaces the server's plugin manager with another class crashes the JVM. The same happens on CanvasMC.

[Section 11.2 of the design](design.md#112-what-plugins-need-to-watch-out-for) lists the differences plugin developers should know about.

## Settings

- Normally you do not need to set anything. Plugins that do not declare support for region threads queue automatically, and plugins that do declare it run their own Folia code.
- If a plugin declares support but behaves wrongly here, add its name to `plugins.queued` to make it queue as well.
- With `plugins.allow-unsupported` turned off, only plugins that declare support are loaded, as on Folia.

See [Configuration](configuration.md) for the details. The [plugin API tests](../compat/plugin-api/README.md) compare the API call by call.
