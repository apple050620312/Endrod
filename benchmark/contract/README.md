# LightCone benchmark contract

<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](README.zh-TW.md)

This folder defines the file formats, commands and metric formulas shared by the benchmark components. Components communicate only through the files, console commands and stdin/stdout defined here. They do not call each other's code.

Current version: `schemaVersion` 1, and all four scenarios are at `version` 1.

## What to read first

| Component you are building | Required reading |
| --- | --- |
| Scenario plugin `bench-scenario` | [PROTOCOL.md](PROTOCOL.md), [SCENARIOS.md](SCENARIOS.md) |
| Metrics plugin `bench-metrics` | [PROTOCOL.md](PROTOCOL.md), sections 1–2 of [METRICS.md](METRICS.md) |
| Load generator `loadgen` | [PROTOCOL.md](PROTOCOL.md) |
| Run script (the runner) | [PROTOCOL.md](PROTOCOL.md), [SCENARIOS.md](SCENARIOS.md), section 7 of [METRICS.md](METRICS.md) |
| Report tool | [METRICS.md](METRICS.md), `metrics-cases/` |
| Correctness checker (the verifier) | S3 and S8 in [SCENARIOS.md](SCENARIOS.md), section 6 of [METRICS.md](METRICS.md) |

When a document and a schema disagree, the schema decides the format and `METRICS.md` decides the formulas. Any disagreement is a bug in the contract: fix the contract instead of interpreting it your own way.

## Terms

- **run**: from one server start to its stop. In statistics, one run is one sample.
- **step**: one load level or one distance within a run. Each step has its own settle period and measure window.
- **bucket**: a 5-second slice of the measure window, numbered from 0 in each step.
- **arm**: one of the versions being compared, labelled `A`, `B` and so on.
- **pair**: a set of runs adjacent in time, with one run for each arm.
- **region**: the unit the server computes in parallel. A server without regions counts as having exactly one, whose id is always `server`.

## Files

| Path | Contents |
| --- | --- |
| `schemas/*.schema.json` | JSON Schema, draft 2020-12. `common` holds shared definitions |
| `protocol/state-machine.json` | Machine-readable state machines and timeouts |
| `scenarios/<id>.default.json` | Default parameters of each scenario. The main setting is view distance 7, simulation distance 4 |
| `examples/<schema>/` | `valid-*.json` must be accepted and `invalid-*.json` must be rejected |
| `examples/invalid-expectations.json` | Where each invalid example should fail, and because of which keyword |
| `examples/transcripts/` | Complete control message exchanges, including normal, world-building, abort and error cases |
| `examples/run-dir/` | The full output of a small S3 test, with all files consistent with each other. The numbers are made up |
| `examples/server-log.txt` | Example of extracting `BENCH` events from a server log |
| `metrics-cases/` | Hand-computed inputs and expected outputs, explained in section 8 of [METRICS.md](METRICS.md) |
| `contract_checks.py` | Cross-field rules that the schemas cannot express (error codes `C01`–`C36`) |
| `reference_metrics.py` | Reference implementation of the metric formulas, used only to check the hand-computed cases. A report tool must implement them itself |

## Output directory of one comparison

```text
<comparisonId>/
  comparison.json        runner       written before the start; runs[].status is updated after each run
  runs/<runId>/
    scenario.json        runner       written before the server starts; plugins read their parameters here
    run.json             runner       written after the server stops; required whether the run succeeded, was invalid or failed
    players.ndjson       bench-metrics
    regions.ndjson       bench-metrics
    rigs.ndjson          bench-scenario   S3 and S8 only
    manifest.json        bench-scenario   S8 only
    loadgen.ndjson       loadgen
    os.ndjson            runner       one line per second, from server ready until it stops
    control.ndjson       runner       every control message sent and received
    correctness.json     verifier     S3 and S8 only
    summary.json         report tool
    runner.log           runner       why the run was aborted; only the line for loadgen ending early has a fixed format, see section 7 of PROTOCOL.md
    gc.log, recording.jfr, server.log, config/   raw data; their format is outside the contract
```

`scenario.json` is the resolved scenario file: `params` already has this pair's variant applied, `variants` is always `[{}]`, and everything else matches the original file. `steps` keeps its original order; the actual order is decided by `scenarioStep` in the `step` command.

Common rules:

- UTF-8, no BOM, LF line endings. NDJSON has one JSON value per line, and the last line must also end with a newline.
- `NaN` and `Infinity` are not allowed. Use `null` when there is no data; do not substitute 0 or 20.
- No object accepts undefined fields.
- A `*.json` file is written to a temporary file first and then renamed, so readers never see a half-written file.
- A `failed` run may leave a truncated last line. Only in this case may that line be skipped. `--run-dir` still reports it.
- Do not record the computer name, user name or user directory. Local paths in `jvm.args` must be replaced with `<HOME>` or `<RUN_DIR>`.

## Time

- `t0UnixMs` is a Unix time in milliseconds that the runner chooses before starting the server. It is passed to every component and equals `startedAtUtc` in `run.json`.
- Every `t` is an integer number of milliseconds relative to `t0UnixMs`.
- At startup, each component computes the offset once from the system clock and afterwards advances only with a monotonic clock (for example `System.nanoTime()`), so that system time corrections cannot cause jumps.

## Checks before a run

Before starting the server, the runner checks the items below. If any of them fails, it does not run and prints the reason:

- The scenario file satisfies the schema and the cross-field rules `C01`–`C07`. Each variant is checked after it is applied, and the message names the rule.
- Each arm's `server.properties` meets the requirements (listen address, online mode, compression, world type, view distance and simulation distance, and so on). Paper, Folia, Canvas and LightCone must all set `sync-chunk-writes=false`, and set `spark.enabled` to `false` in `paper-global.yml`.
- The number of region tick threads equals `tickThreads`.

The runner does not check the other settings in section 1 of [SCENARIOS.md](SCENARIOS.md) (hoppers, activation range, collisions, delayed unloading). You have to confirm yourself that they are the same for every arm.

## Running the tests

You need Python 3.12 or newer and `jsonschema`. Run these from the project root:

```text
uv pip install --python .venv/Scripts/python.exe jsonschema
.venv/Scripts/python.exe benchmark/contract/validate.py
```

To check your own component's output:

```text
.venv/Scripts/python.exe benchmark/contract/validate.py --run-dir <run directory>
.venv/Scripts/python.exe benchmark/contract/validate.py --scenario <scenario file>
.venv/Scripts/python.exe benchmark/contract/validate.py --comparison <comparison.json>
```

The exit code is 0 when everything passes and 1 when there is a problem. Components written in other languages can use `examples/` and `metrics-cases/` directly as test data. The `$id` of each schema uses the domain `lightcone.invalid`, which does not exist. A validator must load schemas from `schemas/` and must not go to the network.

## Versioning rules

Once the contract is frozen:

| Change | What to do |
| --- | --- |
| Adding, removing or renaming a field, or changing a type, unit, enum or meaning | Add 1 to `schemaVersion` |
| Changing a command, event, state machine or timeout | Add 1 to `schemaVersion` |
| Changing a metric formula or a qualifying condition | Add 1 to `schemaVersion` |
| Changing a scenario's layout, parameter defaults, steps, or settle or measure time | Add 1 to that scenario's `version` |
| Enabling a reserved scenario (`S1a`, `S3b`, `S4`–`S7`) | Add 1 to `schemaVersion`; the new scenario starts at `version` 1 |
| Changing only explanatory text, or adding examples that do not change the rules | No version change needed |

- Results with a different `schemaVersion` or `scenario.version` must not be compared with each other.
- Overriding parameters on the command line also makes it a different scenario: runs with different `scenario.params` must not be merged.
- Every change must update the schemas, documents, examples and tests together.

## Design trade-offs

| Decision | Reason |
| --- | --- |
| A run is divided into steps, and `summary.json` records results per step | The load ladder and the distance ladder both finish within a single server start, and one set of metrics per run cannot hold them |
| The runner sets `t` and the measure window for everyone | The plugins, loadgen and system sampling are separate processes; if each started its own clock, their buckets could not be aligned |
| The two plugins use different console commands | Two plugins cannot register the same command, and they cannot call each other |
| Every command is a single JSON value carrying `seq` | There is only one way to parse it, and each reply can be matched to its command. Long parameters go in `scenario.json` instead |
| `regions.ndjson` stores the duration of every tick in `msptSamples` | Per-bucket P95 values cannot be combined into a P95 or P99 for the whole window |
| `isNew` is paired with `isGone` and the actual `seconds` | A region may exist for only half a bucket, and always dividing by 5 seconds would give a wrong TPS |
| The fields are `regionsCreated` and `regionsGone`, not merge and split counts | Periodic snapshots can only see regions appear and disappear. Merges and splits are instead determined by whether players share a region |
| S1b uses two groups of players and tests both directions, approaching and moving apart | It measures the merge and separation distances directly. The condition for separating is usually stricter, so the two directions may give different answers |
| The mob load uses husks, not zombies, and all test mobs are invulnerable | Zombies burn in daylight and also infect villagers, so the entity count could not stay fixed |
| Redstone and hopper results are stored in `rigs.ndjson`, and the rigs are checked for stalling | A completely stalled rig has a count of 0 and 0 ticks; comparing the ratio alone would wrongly call it correct |
| Added `manifest.json` and `correctness.json` | The side that sets up and the side that checks need a shared list format |
| Checks before the start and checks after measuring are separate, and checking happens only after settling | Regions become stable only after chunks have unloaded, so checking too early would give a wrong verdict |
| `failed` takes precedence over `invalid` | A server crash must not disappear as "invalid" just because there was also background load at the same time |

## Initial values not yet calibrated

The numbers below are estimates. Calibrate them first by comparing a version against itself (`aa`) and with single-bot tests. Follow the versioning rules when you change them:

- `machineEntityCount` in S3 (currently 10000, with `machineCalibrated` set to `false`). The goal is for the machine area, running alone on the baseline server, to reach about 8–10 TPS. `full` must not be run before calibration.
- The settle conditions, the various timeouts and the environment validity thresholds.
- The merge and split rhythm of S8, and `minMerges` and `minSplits`.
