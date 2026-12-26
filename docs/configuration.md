# Configuration

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](configuration.zh-TW.md)

The configuration file is `config/lightcone.yml`. It is created the first time the server starts, with a comment on every setting. The comments and the messages on the console are in Chinese only for now; this page describes the same settings in English. The file is read once at startup, so restart the server after a change.

Every setting is listed here. Most of them turn off one behavior that differs from Folia; when it is off, that behavior is the same as in Folia unless the description says otherwise. The defaults are meant for normal servers.

If a value has the wrong type or is out of range, the server does not start, and the console names the setting.

## Region size

Under `regions` in the file.

| Key | Default | Description |
| --- | --- | --- |
| `compact` | `auto` | Only fully loaded chunks affect the size of a region, so regions are smaller and players are less likely to share one. When off, this works as in Folia. `auto` is normally `true`. On a server that came from CanvasMC it is `false`, the same as before: with smaller regions, a place a few hundred blocks away that a plugin reads or changes directly may no longer be in the same region. |
| `section-exponent` | `1` | The side of a section is 2 to this power, in chunks. Range: 0 to 8. |
| `buffer-sections` | `1` | How many sections to keep as a buffer around the fully loaded area. The smaller it is, the more easily regions separate. If this comes to less than 2 chunks it is raised automatically; with `precise-borders` off, the minimum is 5 chunks. Range: 1 to 16. |
| `merge-radius` | `1` | Two regions merge when their sections are within this distance. Range: 1 to 16. |
| `release-delay-ticks` | `60` | How many ticks to wait before unloading a chunk that has left the area. Too short a delay makes regions merge and split repeatedly. Range: 0 to 12000. |
| `precise-borders` | `true` | Region borders depend only on who actually owns a chunk. Places with no region next to them do not become invisible walls, and teleports within the loaded area finish immediately. When off, a few more chunks are kept, as in Folia. |
| `early-split` | `true` | Two sides separate as soon as they are too far apart to merge again. When off, they have to move apart by a further buffer distance first, as in Folia. |
| `skip-failed-tasks` | `true` | When a task that the server scheduled touches another region, it is logged and only that task is given up. A login or teleport that was halfway through is cleaned up, and the player is asked to reconnect if needed. When off, the whole server stops, as in Folia. |
| `early-chunk-tasks` | `true` | When a plugin waits for a chunk to load, that chunk is processed between two ticks, as on Paper. Scheduling is not affected while no plugin is waiting. When off, each chunk takes about three ticks, as in Folia. Read only when the server starts. |
| `tasks-between-ticks` | `auto` | Player input and work handed to a region are processed between two ticks instead of waiting up to 50 ms for the next one. When off, this works like `EDF`, the default scheduler in Folia. `auto` follows `threaded-regions.scheduler` in `paper-global.yml`: `true` for `AFFINITY`, which only CanvasMC has, and `false` for `EDF`. `WORK_STEALING` always works this way, so the setting has no effect there. Read only when the server starts. |
| `wait-for-chunks` | `true` | When the area of a structure block or jigsaw block goes beyond the current region, the whole area is loaded before the block runs, which takes a few more ticks. When off, it runs right away, as in Folia, and fails when the area is too far away. |

## Threads

Under `threads` in the file.

| Key | Default | Description |
| --- | --- | --- |
| `use-more-cores` | `true` | When `threaded-regions.threads` in `paper-global.yml` is automatic (-1), three quarters of the cores run regions. When off, Folia's formula is used, which starts only 2 threads on 16 logical cores. |
| `honor-catchup-ticks` | `true` | `misc.catchup-ticks` in `paper-global.yml` takes effect: when it is set, regions that fall behind run extra ticks. When off, that setting does nothing, as in Folia, and all the lost time is counted at once. |

## Parallel work within a region

Under `parallel` in the file.

| Key | Default | Description |
| --- | --- | --- |
| `enabled` | `true` | Gives read-only calculations within a single region to idle threads. |
| `max-helpers` | `-1` | The maximum number of helper threads. -1 means it depends on the number of cores. Range: -1 to 256. |
| `entity-tracker` | `true` | Runs entity tracking (deciding which players see which entities) in parallel. |
| `pathfinding` | `true` | Before entities are processed, calculates in parallel the paths that are likely to be needed in this tick. If the position, target or blocks have changed by the time a path is used, it is calculated again, so the result is the same as when this is off. |

## Plugins

Under `plugins` in the file.

| Key | Default | Description |
| --- | --- | --- |
| `allow-unsupported` | `true` | Allows plugins that do not declare support for region threads. These plugins queue, and only one of them runs at a time. |
| `native` | `[]` | Names of plugins that are known to support region threads and do not queue. A wrong entry causes data errors. |
| `queued` | `[]` | Names of plugins that are forced to queue. Use this when a plugin declares support but has problems. |
| `queue-known` | `auto` | With `true`, plugins that declare support for region threads but were found in tests to do less, or to fail, when they run directly are queued instead, so that they behave as on Paper. The console lists these plugins and the reason at startup. Plugins listed in `native` are not affected. With `false`, each plugin runs the way it declares. `auto` is normally `true`; when you come from CanvasMC it is `false`, the same as before. |
| `slow-warning-millis` | `50` | Logs a warning when a single run of a plugin takes longer than this many milliseconds. 0 means no warning. Range: 0 to 60000. |
| `partial-searches` | `true` | When a plugin that declares support searches for nearby entities and the area reaches another region, the search still goes ahead. The result does not include the entities there, and a log entry is written. A plugin that uses "nothing nearby" to decide whether to spawn something may spawn too many. When off, an exception is thrown, as in Folia. |
| `shared-main-thread` | `true` | Queued plugins see the same main thread whichever region they run in, and share the contents of `ThreadLocal`, as in Paper. When off, they see the thread of each region, and plugins that remember the main thread fail. |
| `legacy-scheduler` | `auto` | Plugins that declare support for region threads can also use `BukkitScheduler`. Their synchronous tasks stop the other regions before they run. When off, calls throw an exception, as in Folia. `auto` is normally `true`; when you come from CanvasMC it is `false`, the same as before, so that a plugin's own fallback for this case keeps running. |
| `direct-core-calls` | `true` | Queued plugins can call methods of the server core directly from anywhere, for example to show particles, find the nearest player or set off an explosion. When off, this works as in Folia: calls from outside the region at that position fail, and only players in the same region are found. |
| `suggest-queued` | `true` | The first time a plugin that declares support for region threads reads or changes the world on the wrong thread, the console explains what to do. This affects only the message. |
| `borrow-regions` | `auto` | When a plugin that declares support for region threads reads or changes the world on the wrong thread, the other regions stop for a moment so that it can finish. The first time a plugin does this it may still see one exception. After that, its scheduled tasks, commands and event handlers, and the kind of mob behaviour that did this, take turns with the queued plugins. To avoid that first exception, add the plugin to `queued`. If a plugin then waits for another region to finish something, all regions stop until it gives up, and the console says which plugin it is; turning this off avoids that. When off, every such access throws an exception, as in Folia. `auto` is normally `true`. On a server that came from CanvasMC it is `false`, the same as before, as long as `regions.compact` is `false`. |
| `paper-teleports` | `true` | When a queued plugin teleports something, the details match Paper: `teleportAsync` makes riders dismount first, a player carrying passengers cannot change worlds, and no event fires for players who are already offline; a player who dismounts because of a teleport does not cause an extra teleport event. `teleportAsync` stops the other regions while it teleports. When off, it does not stop them, but the results in these cases differ from Paper. |
| `paper-ownership` | `true` | While it is a queued plugin's turn to run, `isOwnedByCurrentRegion` and `isGlobalTickThread` answer yes, as on the main thread of Paper. Some plugins do nothing when the answer is no. When off, they get the real answer, which is no for players and positions in other regions. |
| `stopping-access` | `true` | While the server stops and disables plugins, plugins that declare support can access all regions and global data too, as on Paper. Work that any plugin asks to run on the next tick while it is being disabled, and any `teleportAsync` it calls, is done right away. All regions have already stopped at this point, so nothing else accesses the data. When off, this works as in Folia: such work is refused or never runs, plugins may not finish saving, and a plugin that waits for a teleport keeps the server from stopping. |
| `async-access` | `true` | On their own threads and in asynchronous tasks, queued plugins can read and change entities, read blocks and change world settings, as in Paper. Changing blocks, teleporting, mounting or dismounting, dropping items, opening or closing screens, and adding or removing entities still throw an exception. The same applies to asynchronous tasks that plugins with declared support schedule through `BukkitScheduler`, and to plugins called from an asynchronous task of a queued plugin. When off, all of these throw an exception, as in Folia. |
| `adaptive-queue` | `true` | When the host is busy and threads are slow to wake up, a plugin that is already awake runs first, and the token is only given directly to the one that has waited longest after a longer wait, so that time is not lost waiting for threads to wake up. That wait adjusts itself between 1 and 30 milliseconds. When off, it is always 1 millisecond. |
| `folia-brand` | `true` | Answers yes when a plugin asks whether the server is compatible with Folia. Only then do such plugins use code that supports multiple regions. When off, the answer is no, the same as a server that is based on Folia but has a different name. |
| `canvas-api` | `true` | Provides [CanvasMC's plugin API](compatibility.md#canvasmcs-plugin-api), and treats plugins marked `canvas-supported: true` as supporting region threads. Plugins marked as supporting region threads can create worlds during startup and from the global scheduler. Queued plugins cannot see these classes. When off, this is the same as in Folia: the mark does not count and no plugin can find the classes. |
| `block-state-snapshots` | `auto` | What a plugin gets from `getState()` for blocks such as chests, signs and spawners. `true` gives a copy, as in Paper and Folia, and changes take effect once the plugin calls `update()`. `false` gives the block's own data in the world, which is CanvasMC's default, and changes take effect at once. `auto` follows CanvasMC's `config/canvas-server.yml`, and gives a copy when there is no such file. |
| `world-metadata` | `true` | Plugins can read and write world metadata on any thread. When off, only the global region can, as in Folia, and using it in a player or block event throws an exception. |
| `default-permissions` | `auto` | Permissions that a plugin declares as given to everyone are also registered for normal players. When off, this works as in Folia: such permissions added while the server is running are registered only for operators, and normal players do not get their child permissions. `auto` is normally `true`; when you come from CanvasMC it is `false`, the same as before. |
| `block-entity-count` | `true` | Plugins can ask how many ticking block entities (furnaces, hoppers and so on) a world has. The result is approximate. When off, asking throws an exception, as in Folia. |
| `owned-chunk-callbacks` | `true` | When a plugin asks for a chunk from another thread with `getChunkAtAsync`, the actions it attaches (`thenAccept`, `thenApply`, `whenComplete` and so on) run on the thread that owns the chunk. When off, it works as in Folia: if the chunk happens to finish loading first, the action runs on the plugin's own thread, where reading blocks fails. |
| `sync-task-limit-millis` | `250` | How many milliseconds the synchronous tasks (`BukkitScheduler`) of all plugins may take in one tick. Beyond that, plugins that have run at least 100 tasks in the tick start to fall behind: the rest are done in batches over the following ticks, several such plugins take turns, and the console logs it. A plugin's own tasks keep their order, but the order between plugins can change. If new tasks keep arriving faster than they are done, the backlog keeps growing and this number should be raised. They are finished when the server stops, for up to 30 seconds. 0 means no limit, and everything runs at once, as in Paper. Range: 0 to 60000. |
| `region-turns` | `true` | After synchronous plugin tasks have stopped all regions, every region gets to finish one tick before the next global tick starts. The wait is never longer than the stop itself, and at most 1 second. When off, the global tick starts on its own schedule, as in Folia, and players may stay frozen when plugins are very heavy. |

## Events for older plugins

Under `events` in the file.

| Key | Default | Description |
| --- | --- | --- |
| `pre-login` | `true` | Fires the old `PlayerPreLoginEvent` when a player logs in. When off, it does not fire, as in Folia. Ban list or whitelist plugins that use only this event stop working, and anyone can get in. |
| `spawn-location` | `true` | Fires `PlayerSpawnLocationEvent` when a player joins, so a plugin can decide where the player appears. When off, it does not fire, as in Folia. |
| `conversations` | `true` | Plugins can ask a player questions in chat and read the answers (the Conversation API). When off, an error occurs when the player answers, as in Folia. |
| `sync-chat` | `true` | Fires the old `PlayerChatEvent` and `ChatEvent` when a player chats. When off, they do not fire, as in Folia, and chat filter plugins that use only these events have no effect. |
| `native-plugins` | `auto` | Plugins that declare support for region threads also receive the events that Folia does not fire: teleports, world changes, respawns, portals, the join position, autosaves, unloading a world with `unloadWorldAsync`, and the old events above. When off, only queued plugins receive them. `auto` is normally `true`; when you come from CanvasMC it is `false`, the same as before, so that handlers that have never run do not suddenly start running. In that case the `WorldSaveEvent` of `/save-all` and of plugins calling `World.save()` also goes to queued plugins only. |
| `check-unheard` | `auto` | When a plugin fires an event on the wrong thread and no plugin listens to it, `true` throws an exception, as in Paper and Folia, and `false` does nothing, as in CanvasMC. If any plugin listens, it always throws. `auto` is normally `true`; when you come from CanvasMC it is `false`, the same as before. |

## Commands

Under `commands` in the file.

| Key | Default | Description |
| --- | --- | --- |
| `teleport-keeps-rotation` | `true` | When a teleport command gives no rotation, the player keeps the current one; when teleporting to another entity, that entity's rotation is used. This is the same as vanilla. When off, the rotation is reset to zero, as in Folia. |
| `restart` | `true` | Provides the `/restart` command. It runs `restart-script` from `spigot.yml` only after everything is saved, and kicks players with `messages.restart`. When off, this works as in Folia: the command does not exist, and when a plugin asks for a restart, the server may end before it has saved, losing recent progress, or hang without ending. |
| `block-and-proxied-senders` | `true` | Any plugin can run commands as a command block or as a proxied sender. When off, only queued plugins can; other plugins get an exception, as on Folia. |
| `command-blocks` | `auto` | Command blocks and command block minecarts run their commands when `enable-command-block` is on in `server.properties`. When off, they do nothing, as in Folia. `auto` is normally `true`; when you come from CanvasMC it is `false`, the same as before. |
| `functions` | `auto` | Data packs can run functions on their own: at startup, every tick, as advancement rewards, as enchantment effects and when scheduled. When off, none of these run, as in Folia; operators can still use `/function`. `auto` is normally `true`; when you come from CanvasMC it is `false`, the same as before. |
| `wait-for-targets` | `auto` | When the target of a command is in another region, `true` stops all regions and finishes the command right away, with the same result as on Paper. `false` works as in CanvasMC: commands such as `give`, `effect`, `tp`, `setblock`, `time` and `tag` are handed to the region of the target, and `scoreboard` and `team` take effect directly, also after `execute as`, `execute at`, `execute if entity` or `execute if score`. Other regions do not stop, but the target may not have changed yet when the command ends. Commands such as `item`, `data` and `function` still stop all regions; while one region is busy, the others keep running and the command is tried again a moment later. A command sent through RCON gets an empty response in that case. `auto` is normally `true`; when you come from CanvasMC it is `false`, the same as before. |

## Movement across regions

Under `handoff` in the file.

| Key | Default | Description |
| --- | --- | --- |
| `enabled` | `true` | Fast-moving entities can cross region borders. When off, they stop at the border, as in Folia. |
| `chunk-loads-per-entity` | `8` | The maximum number of chunks that one entity can ask to load per tick. Range: 1 to 1024. |
| `chunk-loads-per-world` | `64` | The maximum number of chunks that one world loads for moving entities per tick. When this is used up, entities arrive a little later. Range: 1 to 65536. |
| `max-chunks-per-move` | `1024` | The maximum number of chunks a projectile moves through in one tick. The rest is left for the next tick. Range: 16 to 65536. |

## Teleports

Under `travel` in the file.

| Key | Default | Description |
| --- | --- | --- |
| `keep-open-screens` | `auto` | When a player teleports to another region of the same world, `true` keeps the open screen, the cursor item and the items in the crafting grid as in vanilla. `false` always closes the screen before the teleport without telling plugins or the client, as in Folia. `auto` is normally `true`; when you come from CanvasMC it does what CanvasMC does: the screen is closed before a teleport to a distant place that is not loaded, and plugins and the client are told. |
| `paper-respawn` | `auto` | Respawning after death, or returning after the end credits, works as on Paper: flight given by plugins is reset, death effects such as Oozing and Weaving take place, and no close event fires when no screen was open. When off, this works as in Folia: flight is kept, these effects do not happen, and one extra close event fires. `auto` is normally `true`; when you come from CanvasMC it is `false`, the same as before. |
| `loading-screen` | `auto` | With `true`, a player who teleports far away or to another world sees the loading screen as soon as they leave, until they arrive. Teleports to a nearby place that is already loaded do not show it. With `false`, as on Paper and Folia, they only switch once the destination is ready, and there is no loading screen when they stay in the same world. `auto` follows CanvasMC's `display-world-load-screen-for-cross-region-transfers` and is `false` without its configuration file. |

## Worlds

Under `worlds` in the file.

| Key | Default | Description |
| --- | --- | --- |
| `runtime-changes` | `true` | Plugins can create and unload worlds while the server is running. All regions stop while this happens. When off, plugins get an `UnsupportedOperationException`, as in Folia. |
| `stop-to-create` | `auto` | When a plugin that declares support for region threads creates a world, `true` stops all regions, and the plugin can use the new world directly afterwards. `false` works like CanvasMC: only the global thread is busy, the other regions keep running, and the plugin has to hand its work to the regions of the new world. If any plugin has to queue, all regions always stop. `auto` is normally `true`. On a server that came from CanvasMC it is `false`, the same as before. |

## Time

Under `time` in the file.

| Key | Default | Description |
| --- | --- | --- |
| `clocks-catch-up` | `true` | When the server falls behind, the day-night clock catches up by the same number of ticks as the game time. When off, this works as in Folia: day and night become slower and slower, and mobs that are timed for the whole world, such as the wandering trader, slow down too. |

## Large numbers of mobs

Under `entities` in the file.

| Key | Default | Description |
| --- | --- | --- |
| `section-boxes` | `true` | When searching for entities in an area, first rules out those that cannot be touched, using bounding boxes stored in one continuous array. The result is the same as when this is off. |
| `sensor-sort` | `true` | When a mob senses nearby entities, the distance to each one is calculated only once before sorting. The result is the same as when this is off. |
| `target-search` | `true` | When a mob looks for a target, line of sight is checked only for candidates that could change the result. The result is the same as when this is off, with one exception: when a mob pauses because nearby players leave or change worlds, or because a plugin moves the mob away, it keeps its earlier line-of-sight result until it looks at that target again. If blocks in between change during that time, the result may differ. |
| `brain-steps` | `true` | Mobs such as villagers try dozens of behaviors every tick. Those that cannot start are ruled out first by checking which memories are present. The result is the same as when this is off. |
| `poi-search` | `true` | When villagers search for beds, workstations and bells, a fixed-size table records the area already searched. The result is the same as when this is off. |

## Memory

Under `memory` in the file.

These settings do not change gameplay or save files.

| Key | Default | Description |
| --- | --- | --- |
| `shared-advancements` | `true` | All players share the triggers of advancements and recipes, and a player's own progress is created only when it is needed. When off, each player gets a separate copy on login, as in Folia. |
| `compact-sections` | `true` | Sections with only a few kinds of blocks do not create lookup tables they do not need, and empty ones share one. When off, this works as in Folia. |
| `lazy-random-tick-index` | `true` | Creates the index only when a section first gets a block that ticks randomly. When off, it is created on load, as in Folia. |
| `skip-unread-ranges` | `true` | Does not record three kinds of player ranges that the server never reads. Only plugins that read internal classes directly may need this off. When off, this works as in Folia. |
| `track-offline-players` | `true` | Records players who stay in memory after leaving. Use `/lightcone offline` to see them and find plugins that do not release players. Only names and times are kept, and this does not keep player objects in memory longer. |
| `lazy-containers` | `true` | When a chunk loads, the items in chests, barrels and shulker boxes are kept compressed and are read only when someone first uses them. Save files do not change. When off, they are read on load, as in Folia. |
| `release-retired-tasks` | `true` | Tasks that plugins scheduled on an entity never run once the entity is gone, so they are released after the plugins have been told. When off, as in Folia, they stay in memory for as long as a plugin keeps the entity. |

## Connections

Under `connections` in the file.

| Key | Default | Description |
| --- | --- | --- |
| `honor-player-shuffle` | `true` | `settings.player-shuffle` in `spigot.yml` takes effect, and the order in which players are processed is shuffled at the interval it gives. When off, it is shuffled every tick, as in Folia. |
| `joins-per-tick` | `true` | `misc.max-joins-per-tick` in `paper-global.yml` is the number of players who can log in per tick, as in Paper. When off, this works as in Folia: it limits how many players can be logging in at the same time, and players waiting on the resource pack screen block others. |
| `reset-position-on-join` | `true` | Movement checks for a player who just joined start from the position where the server put them. When off, as in Folia, the first step of a player with a fast connection can count as moving too quickly: the player is pulled back and the console shows `moved too quickly`. |

## Network

Under `network` in the file.

| Key | Default | Description |
| --- | --- | --- |
| `lenient-keepalive` | `auto` | The server checks every connection once per second. `true` is lenient: replies that are out of order, repeated or late do not disconnect the player, who is only disconnected after 30 checks in a row (normally 30 seconds) without any valid reply. This helps players with an unstable connection. When the player's region falls behind, there are fewer checks, so that time does not count against the player. `false` works as in Paper and Folia, where a reply that is out of order or unknown disconnects the player at once. `auto` follows `networking.purpur-alternative-keepalive` from CanvasMC, and is `false` when there is no CanvasMC configuration file. |
| `filter-velocity` | `auto` | With `true`, only dropped items, eyes of ender, squid, shulker bullets and the ender dragon still get separate velocity packets during regular entity updates, which uses less bandwidth. The positions of all other entities are still updated as usual, and so are knockback, fireballs and the velocity sent when an entity first appears. `false` works as in Paper and Folia and sends the velocity of every kind of entity. `auto` follows `networking.filter-velocity-packet` from CanvasMC, and is `false` when there is no CanvasMC configuration file. |

## Management server

Under `management-server` in the file.

| Key | Default | Description |
| --- | --- | --- |
| `run-requests` | `true` | Runs requests received through the server management protocol (`management-server-enabled` in `server.properties`). When off, almost all requests fail, as in Folia. |

## Crash protection

Under `crash-protection` in the file.

**Turning any of these off brings back cases in which the whole server stops.** Do it only to compare with Folia.

| Key | Default | Description |
| --- | --- | --- |
| `players-moved-while-tracked` | `true` | The server keeps running when a plugin teleports a player away in the event for a player starting to see an entity. When off, this works as in Folia, and the whole server may stop. |
| `players-leaving-while-tracked` | `true` | After a plugin moves the player or the entity to another region in that same event, the entity is no longer sent. When off, this works as in Folia: players keep seeing entities that are no longer there, and if the entity is an item frame holding a map, the whole server stops. |
| `misplaced-entities` | `true` | When an error leaves an entity with a position in another region, it is pulled back to the chunk it is in, and a log entry is written. When off, this works as in Folia, and the whole server stops the next time the entity moves. |
| `delay-teleports` | `true` | A teleport by a plugin is delayed by one tick when the entity is being added to the world or is changing chunks, or when the player is still joining. When off, this works as in Folia, and the whole server stops. |
| `verify-arrivals` | `true` | Checks the position and vehicle of a player or entity on arrival and restores them if they were changed. Errors that happen in the old region after the player has left are only logged. When off, this works as in Folia: these cases stop the whole server or kick the player. |
| `reject-foreign-moves` | `true` | When a plugin directly changes the position of an entity in another region, or of a player or entity that is teleporting, respawning or logging in, the position stays as it was and the console names the plugin. Cases where Folia throws an exception still throw the same one. When off, this works as in Folia: the position is changed first, and the whole server may stop when the entity arrives. |
| `finish-region-changes` | `true` | When some data fails to move while regions merge or split, or the list of regions does not match, the error is logged and the rest of the data is still moved. When off, this works as in Folia: the new region is never registered, and the whole server stops then or when nearby chunks load later. |
| `keep-core-parts` | `true` | When a plugin replaces the server's schedulers with its own, the server keeps using the original ones, and plugins get the replacement. When off, the server also uses the replacement, and if its class is different the whole server stops, possibly without saving. |

## Saving

Under `saving` in the file.

**Turning any of these off can lose data, except for `fast-shutdown`.** Do it only to compare with Folia.

| Key | Default | Description |
| --- | --- | --- |
| `autosave-shared-data` | `true` | Regularly saves the data that a whole world shares, such as the scoreboard, weather, time, raids and the dragon fight, following `ticks-per.autosave` in `bukkit.yml`. When off, this works as in Folia: only maps are saved regularly, and the rest is saved on a normal shutdown. After a crash, that data goes back to what it was when the server last started. |
| `protect-shared-data` | `true` | When a shared data file cannot be read, it is backed up before new content is written, and a failed write is tried again next time. When off, this works as in Folia: a file that cannot be read is overwritten and its data cannot be recovered, and after a failed write there may be no further saves. |
| `protect-player-data` | `true` | When a player's data file cannot be read, the login is refused and the file is left as it is. Unreadable advancements and statistics are backed up first. When off, this works as in Folia: the player joins as a new player, and on leaving, an empty inventory overwrites the original data. |
| `load-without-lock` | `true` | While shared data is being read for the first time, a plugin can read other data at the same time. When off, this works as in Folia: such a plugin gets a Recursive update exception or makes the server hang. |
| `fast-shutdown` | `true` | On shutdown, once all regions have stopped, every core is used to compress chunks, and all files are waited for at the same time while they are written to disk. The saved content is the same as with this off. When off, this works as in Folia: chunks are compressed with the number of threads set in `paper-global.yml` and files are waited for one by one, which takes long when players are spread out. |
| `players-first-on-shutdown` | `true` | On shutdown, players are saved before chunks, as on Paper. If a panel kills the server before all chunks are saved, the inventories and positions of the players are already stored. The inventories are then newer than the world, so an item may exist twice or be missing. When off, this works as in Folia: players are saved last, and a forced stop may leave all of them unsaved. |
| `save-all-by-region` | `true` | With `/save-all`, each region saves its own chunks and players on its own tick while the others keep running. The command reports success once everything is saved, and RCON waits for that before it answers. When off, all regions stop and one thread saves everything in turn, which takes longer the more chunks are loaded. When a queued plugin runs the command, all regions always stop and the save is finished on the spot. Folia does not have this command. |

## Coming from CanvasMC

Under `compat`. These settings do nothing when there are no files from CanvasMC. See [Compatibility](compatibility.md#coming-from-canvasmc) for how to switch.

| Key | Default | Description |
| --- | --- | --- |
| `canvas-config` | `true` | When the server folder has CanvasMC's `config/canvas-server.yml`, the server counts as coming from CanvasMC: the settings that are `auto` follow CanvasMC's settings and behaviour, so that plugins keep working the way they did. The console lists at startup which ones follow its behaviour; to get the vanilla or Paper behaviour instead, set them to `true`. The file is only read, never changed. Features you lose by switching are listed one by one in the console at startup. If barrels or ender chests are set to more than 3 rows, the server refuses to start, because the items in the extra rows would be lost. When off, the file is not read at all. |
| `canvas-data` | `true` | Keeps the data that CanvasMC stores in the world folder, so that it can still be read if you switch back. Ender pearls that were still flying when their player left are read at login, and then kept in the player's save file, as in vanilla. The view and simulation distance that CanvasMC stored for each world are used and left as they are. Worlds with a number in `spigot.yml` follow `spigot.yml` instead. When off, this data is neither read nor written, and CanvasMC resets the spawn point and difficulty of every world when you switch back. |

## Per-world settings

These settings go under `world-settings`. `default` applies to every world. To make one world different, add its name and write only the settings you want to change:

```yaml
world-settings:
  default:
    locator-bar: true
  minecraft:the_nether:
    locator-bar: false
```

The name can be the full key, such as `minecraft:the_nether`, or the Bukkit world name, such as `world_nether`. If both are present, the full key wins. Worlds that plugins create while the server is running also use these settings.

| Key | Default | Description |
| --- | --- | --- |
| `special-mobs-per-world` | `auto` | Wandering traders, pillager patrols, phantoms, cats and zombie sieges are timed for the whole world, as in vanilla. When off, each region has its own timers: the more spread out the players are, the more often these appear, and the wandering trader's chance is not saved. `auto` is normally `true`; when you come from CanvasMC it is `false`, the same as before. |
| `ender-pearls-follow-owner` | `true` | When a player logs out, ender pearls still in flight are saved with the player and continue at the next login, as in vanilla. When off, the pearls stay in the world. |
| `end-credits` | `true` | Plays the credits the first time a player leaves the End through the exit portal, as in vanilla. When off, the player goes straight to the respawn point. The credits are only shown in the vanilla End, so only the value for `minecraft:the_end` counts. |
| `stay-when-no-nether-portal` | `true` | When there is no Nether portal on the other side and no place to build one, the player or entity stays where it is. Spectators can only use portals that already exist. This is the same as vanilla. When off, they are sent straight to the destination coordinates and may get stuck in blocks, and spectators also create new portals. |
| `bonus-chest` | `true` | Places the bonus chest when a world is created with `--bonusChest`. When off, that option has no effect. |
| `respawn-anchor-uses-charge` | `true` | Respawning at a respawn anchor uses one charge, as in vanilla. When off, the charge does not go down and the anchor can be used forever. |
| `vanilla-respawn-search` | `auto` | Without a bed or respawn anchor, a safe respawn position is searched for in vanilla order, and the respawn world set by command is used. When off, the position is picked at random within the range, and players always respawn in the main world. Whether the respawn world is used depends on this setting of the main world. `auto` is normally `true`; when you come from CanvasMC it is `false`, the same as before. |
| `locator-bar` | `true` | Shows the locator bar. When off, it shows nobody, whatever the game rule says. |
| `end-gateway-first-use` | `true` | When an End gateway is used for the first time and finds its exit, it immediately sends the players and entities waiting in it, and remembers the exit. When off, the first use only looks for the exit, and you have to leave and touch it again to be teleported; the arrival point is also half a block higher. |
| `end-gateway-holds-pearls` | `true` | While a gateway is looking for its exit for the first time, an ender pearl thrown into it stops and waits inside. When off, the pearl flies straight through. This also needs `end-gateway-first-use`. |
| `instant-ender-pearls` | `true` | An ender pearl teleports the player at the moment it hits, and no endermite appears on peaceful difficulty, as in vanilla. When off, the teleport is always one game tick later. |
| `instant-pet-teleports` | `true` | A pet catching up with its owner teleports at once, as in vanilla. When off, it is always one game tick later. |
| `mob-cap-whole-world` | `auto` | When `per-player-mob-spawns` in Paper is off, the mob cap applies to the whole world, as in vanilla. When off, each region has its own cap, and the total number of mobs grows with the number of regions. `auto` is normally `true`; when you come from CanvasMC it is `false`, the same as before. |
| `mob-despawn-whole-world` | `auto` | Whether a mob despawns depends on the nearest player in the whole world, as in vanilla. When off, mobs in regions with no players nearby never despawn. `auto` is normally `true`; when you come from CanvasMC it is `false`, the same as before. |
| `spawners-see-all-players` | `true` | Spawners with an activation range of more than 32 blocks can see players in other regions. When off, they see only players in the same region. |
| `redstone-across-regions` | `true` | When redstone, rails, tripwires and other block updates reach the edge of a region or a place that is not loaded, they are passed on to the neighboring region and are not lost. When off, they are dropped, and redstone machines may get stuck. |
| `credit-players-in-other-regions` | `true` | When the owner of a trident or arrow has already gone to another region, the trident still flies back to the owner, and kills, scores and advancements still count. When off, the trident does not come back, others can pick it up, and the kill does not count. |
| `dragon-fight-across-regions` | `true` | When the ender dragon dies far from the exit portal, the exit and the gateway are created by the region where the exit portal is. When off, an exception occurs and the server may stop. This is more likely with `regions.compact` on. |
| `leash-across-regions` | `true` | When the player holding a leash is already in another region, the leash breaks and drops at once, the same as in vanilla when the distance is too great. When off, it takes 5 seconds longer. |
| `bees-remember-flowers` | `true` | When a bee is too far from its flower or hive, it only stops going there for a while, and still remembers the place when brought back, as in vanilla. When off, it forgets the place. |
| `spectator-camera-follows` | `true` | When the target of a spectator teleports far away, the camera stays on the target and follows it. When off, the camera first switches back to the spectator and then jumps to the new place. |
| `keep-block-tick-priority` | `true` | When two regions merge, the execution order of blocks such as repeaters and comparators is kept. When off, the order changes, and redstone machines may give different results. |
| `keep-block-tick-save-time` | `true` | When two regions merge, the save times of scheduled block ticks are adjusted too. When off, autosave may miss scheduled block ticks that have not yet run in chunks that were just merged. |
| `keep-idle-player-spawn-range` | `true` | After regions merge or split, the area around a player who has not moved still counts for mob spawning. When off, fewer mobs spawn around idle players until they move. |
