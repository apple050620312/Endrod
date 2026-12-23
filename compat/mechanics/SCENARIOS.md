# Scenario descriptions

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](SCENARIOS.zh-TW.md)

The code is in `plugin/src`. This document explains what each contraption tests and why it is built that way.

## Common approach

- Each contraption is built on its own plot. Plots come in clusters of four: they are 16 chunks apart within a cluster and 128 chunks apart between clusters. On a server with regionized execution, different clusters belong to different regions and run at the same time; whether one cluster is in one region depends on the server's region size.
- Contraptions whose names end in `.in` sit entirely within a single chunk; `.edge` ones straddle a corner at coordinates that are multiples of 256, which is a boundary of chunks, chunk groups and the region grid all at once.
- Each tick records first and acts afterwards, so record t is the state before action t.
- Spawned entities have a fixed initial velocity, and their entity ids are always multiples of 40. Some behaviors of dropped items and mobs take turns according to "age plus id", so different ids give different results regardless of the kind of server.
- Every contraption states how many times it must change at least. A contraption that does not move, a scenario that does not finish, or a missing file all count as failures.

## Tick-by-tick comparison (EXACT)

| Name | Contents |
| --- | --- |
| `repeater_clock` | Repeaters with delays 1, 2, 3 and 4 in a ring, with a period of 20 |
| `comparator` | Reading how full a chest is, reading through a block, and self-oscillation in subtraction mode |
| `observer_clock` | Two observers watching each other; a relay of 12 observers |
| `torch_burnout` | Toggling a redstone torch repeatedly until it burns out, then waiting for it to recover |
| `zero_tick` | Pulses 0–4 ticks long applied to sticky pistons, normal pistons and repeaters |
| `piston_push` | Pushing 12 blocks; 13 must not move; sticky pistons pulling slime and honey blocks |
| `slime_honey` | Slime blocks bouncing dropped items and minecarts; honey blocks carrying a minecart |
| `rails` | Powered rail chains (limit of 8 rails), minecarts hitting each other back and forth, detector rails |
| `instant_chain` | 14 blocks of redstone wire switching on and off at once; 24 blocks of vines losing support and all disappearing in the same tick |
| `piston_chain` | Each piston is started by the redstone block pushed out by the previous one, and on retraction the whole chain finishes within the same tick |
| `note_target` | Note block pitch and play count; the signal from an arrow hitting a target block |
| `sculk`, `sculk_calibrated` | Sculk sensors, triggered once each inside, exactly at and 1 block beyond the detection radius (8 and 16 blocks) |
| `hopper_chain` | A chain of 12 hoppers, locking one partway and releasing it, checking the total |
| `hopper_minecart` | Chest → hopper minecart → hopper → chest, checking the total |
| `dropper_dispenser` | A dropper putting items into a chest; a dispenser placing and collecting water |
| `crafter` | A crafter crafting continuously |
| `sorter` | An item sorter made of filter hoppers, comparators and redstone torches, checking the total and whether anything is sorted wrongly |
| `furnace_brew` | The remaining time of a furnace, blast furnace, smoker and brewing stand on every tick |
| `composter` | A hopper feeding a composter, and another hopper taking out bone meal |
| `water_transport` | Water carrying three kinds of items into hoppers, checking the total |
| `water_spread`, `lava_spread` | Spreading, and receding after the source is removed |
| `lava_water` | Producing obsidian, cobblestone and stone |
| `falling` | Falling sand and gravel; concrete powder falling into water and hardening |
| `support` | Chain reactions after scaffolding, leaves and snow layers lose support |
| `tnt_chain` | Six TNT pushing each other, three of which explode one after another in the same tick |
| `projectiles` | Arrows and snowballs at 0.6–8 blocks per tick |
| `boat`, `leash` | Boats on ice and falling into water; leads holding and breaking |
| `golem` | Building iron golems and snow golems |

## Edge of the loaded area (LOAD_EDGE)

Only one chunk is loaded, with no players around it. `edge_wire` is redstone wire and vines that extend into the last loaded chunk; `edge_projectile` and `edge_tnt` are arrows that fly out of the ticking area and TNT that explosions push out of it.

## Comparing results only (OUTCOME)

The process involves randomness, or needs another world to be loaded asynchronously: `villager_job` (a villager takes a job), `breeding` (exactly one offspring), `portals` (nether portals and end gateways; items must not be lost or multiplied), `pearl` (an ender pearl takes the player to where it lands).

## Scenarios with randomness (STAT)

`crops` (random tick speed 20, measuring the average wheat growth stage at ticks 600, 1200 and 1800), `spawner` (number of spawns from a monster spawner), `drops` (the rate at which gravel drops flint and oak leaves drop saplings), `natural_spawn` (average number of hostile mobs in a dark room). For the basis of the tolerances, see the README.

## Region merges and splits (REGION)

Four pairs of plots, the two plots of each pair 112 chunks apart, each with 14 contraptions. Once every 480 ticks, three bots stand in the middle for 60 ticks and then leave, which joins the two regions and separates them again; the pairs are offset by 120 ticks. The actual number of merges and splits and the ticks at which they happened are recorded in the `# note` of each file.

- Both sides of pairs 0 and 2 run at 20 TPS and record 2200 ticks.
- Plot a of pair 1 sleeps an extra 75 milliseconds every tick; plot b of pair 3 sleeps an extra 100 milliseconds half of the time. The tick counts of the two sides drift further and further apart, and each records 1200 ticks.

| Name | What it tests |
| --- | --- |
| `clock`, `observer` | The period of repeater and observer clocks |
| `burnout` | The redstone torch burnout count and the 160-tick recovery time |
| `hopper` | Hopper cooldown: one item circling between four hoppers, plus a hopper chain |
| `furnace`, `brewing` | The remaining time goes down by exactly 1 every tick |
| `fluid` | Scheduling of water and lava |
| `piston` | A moving block with a minecart on top |
| `minecart` | The position of a minecart going in circles |
| `entity_order` | Two hopper minecarts competing for the same chest, which depends on the execution order of entities |
| `tick_order` | Two droppers triggered in the same tick, which depends on the order of scheduled blocks |
| `ages` | Entity age, growth and remaining potion duration |
| `tnt` | Fuse and push force |
| `daylight_phase` | A daylight detector updates once every 20 ticks; the phase must not jump after merges and splits |
