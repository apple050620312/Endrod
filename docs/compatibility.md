# Plugin compatibility

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](compatibility.zh-TW.md)

Paper plugins that do not declare support for region threads can be loaded without changes. They take turns, and only one plugin's code runs at a time. [Section 8 of the design](design.md#8-plugin-compatibility-layer) explains how.

To check compatibility, we run the same plugin on LightCone and on Paper 26.3 and compare the results. The numbers below only cover the actions we tested. Most features of these plugins have not been tested.

## Six kinds of plugins

The goal is to support the first four kinds. We do not plan to add CanvasMC's own plugin API, because few public plugins use it: a GitHub search on 2026-12-25 found about 15 plugin projects, while 4,128 plugins on Modrinth are marked as supporting Folia.

| Kind | Today | How it runs |
| --- | --- | --- |
| Bukkit plugins | Work | Take turns |
| Paper plugins | Work | Take turns |
| Plugins adapted to Folia | Work | Directly in each region, except a few that [queue by default](#plugins-that-queue-automatically) |
| Plugins written for Folia | Folia's API is all there, but we have not tested this kind on its own yet | Directly in each region |
| Plugins adapted to CanvasMC | Partly work. Features that only CanvasMC has do not take effect | Directly if they are also marked as supporting Folia. Those marked only `canvas-supported` take turns |
| Plugins written for CanvasMC | Not supported, because CanvasMC's own plugin API is not included | |

The tests below compare with Paper. About a third of the public plugins we tested are marked as supporting Folia.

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

The console lists them at startup. `plugins.queue-known` turns this off completely, and `plugins.native` makes single plugins run directly again.

The cost is that other regions wait while these plugins work. When WorldEdit changed about one million blocks at once, the other regions stopped for about 2.6 seconds, close to Paper. Running it directly avoids that, but then it cannot edit other regions. Other plugins may have the same problem.

## Known problems

- **With many heavy plugins, the whole server stalls for longer than Paper.** With 48 simulated players and 41 plugins, TPS is about the same as on Paper, but the longest stall in each run was 15.6 seconds, compared with 6.9 seconds on Paper. In one earlier run the server stalled for about 37 seconds and 7 players were disconnected. See [Benchmarks](benchmarks.md#with-many-heavy-plugins) for the numbers and the cause. We are working on a fix.
- The busier the queued plugins are, the longer the other regions wait and the less several cores help. See [design, section 8.6](design.md#86-cost).

[Section 11.2 of the design](design.md#112-what-plugins-need-to-watch-out-for) lists the differences plugin developers should know about.

## Settings

- Normally you do not need to set anything. Plugins that do not declare support for region threads queue automatically, and plugins that do declare it run their own Folia code.
- If a plugin declares support but behaves wrongly here, add its name to `plugins.queued` to make it queue as well.
- With `plugins.allow-unsupported` turned off, only plugins that declare support are loaded, as on Folia.

See [Configuration](configuration.md) for the details. The [plugin API tests](../compat/plugin-api/README.md) compare the API call by call.
