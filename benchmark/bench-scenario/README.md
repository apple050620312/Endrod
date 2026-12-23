# bench-scenario

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](README.zh-TW.md)

A plugin that sets up the S1b, S2, S3 and S8 scenarios on Paper, Folia, Canvas and LightCone 26.3. All four servers use the same jar.
Commands, events and file formats are defined by [`contract/`](../contract/).

## Building and testing

```bash
./gradlew -p benchmark :bench-scenario:build
python benchmark/contract/validate.py --run-dir benchmark/bench-scenario/build/contract-check/S3
python benchmark/contract/validate.py --run-dir benchmark/bench-scenario/build/contract-check/S8
```

The unit tests run the whole flow against a fake in-memory server and write the S3 and S8 output to `build/contract-check/`, which the contract's checker then validates.
The tests do not start Minecraft, so the items below have to be confirmed on a real server.

## Requirements for use

- The launch arguments must include `-Dbench.runDir`, `-Dbench.runId` and `-Dbench.t0UnixMs`, and the run directory must contain `scenario.json`.
- `build` accepts only an empty default superflat world (grass at y = -61). Before `prepare`, restore the world that `build` produced.
- `finish` does not remove mobs or dropped items, because the S8 checks after the server stops need them. Every run starts from the restored world and does not rely on the plugin to clean up.

## What to verify on the first server run

1. All four servers load the plugin and send `ready`, with the correct `serverKind`.
2. `build` of the same scenario produces the same `structureSha256` on all four servers, and `prepare` matches after the server is stopped and restarted.
3. Run S3 on Paper first: clocks fire once every 20 ticks, hoppers move one item every 8 ticks, and `rigs_running` passes for all of them. This is the first time the rig design runs on real redstone.
4. Villagers recognize the beds and workstations; mobs do not pass through walls or leave the layout area.
5. The largest step of S2 can set up 25,000 mobs within 300 seconds, and `entity_count` passes.
6. On Folia, Canvas and LightCone, `groups_separate` is judged correctly in S2 and S8.
7. After region merges and splits in S8, rig counting is not interrupted; shuttle players have items to drop the whole time; the item and mob checks after the server stops pass.
8. Sending `abort` during measurement, and having a player leave partway, both get the replies the contract requires.
9. Compare MSPT with and without rig counting active. The plugin reads every clock's output every tick and listens for hopper move events.
