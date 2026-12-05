# Replacing the fixtures with a judge-supplied dataset

How to run the platform on a dataset that is not the one in `fixtures/`. No code change, no rebuild: one environment variable, a restart, a reset, a replay.

Everything below was run on 2026-12-05 against a dataset generated with `--seed 7` (see [Tested](#tested-seed-7)). Anything I did not run is marked *not run*.

## 1. What the platform expects

The dataset is a **folder** of `.json` files in the same format as `fixtures/` ([FIXTURE_FORMAT.md](FIXTURE_FORMAT.md)). The folder can have any name and live anywhere; file names are free, but these conventions help:

| Item | Needed? | What it does |
|---|---|---|
| `corrected/scenario-A.compact.json` ... `corrected/scenario-H.compact.json` | Same layout as `fixtures/`: **yes** if you use the one-click demo button | The console's *Run scenario A end to end* button picks `scenario === 'A'` and prefers a path containing `corrected`, else any replayable A. [ScenarioRunner.tsx](../frontend/src/components/runner/ScenarioRunner.tsx) |
| `index.json` next to the files (`scenarios[].id`, `title`, `file`, `counts`) | **Yes for the UI button**, no for the API | The scenario letter and title shown in the console come from `index.json`. Without it the files are still listed and replayable (`scenario` is `null`, so the *Run scenario A* button is disabled; use the row's **Replay** button or the API). *Run*: removed `corrected/index.json`, `GET /scenarios` showed `scenario: null`, replay of B still worked (it reads its letter and title from the file itself). |
| `advanced/scenario-I..Q.json`, `advanced/variants/*.json`, `agentic/llm-faults.json` | No | Listed under *More scenarios*; replayable the same way. |
| Top-level keys | At least one of `request_observations`, `metric_series`, `log_lines`, `trace_spans`, `config_revisions`, `counters`, `otlp`, `change_events` | A `.json` without any of them is listed with `replayable: false` and cannot be replayed. [FixtureDecoder.java](../app/src/main/java/com/chabagan/ops/app/ingest/FixtureDecoder.java) |
| `context.services` inside the file | Optional | If present it **overrides** `config/directory.yaml` for that dataset (replay result: `directory_source: "fixture"`). If absent, `config/directory.yaml` is the directory (`"config"`). |

Rules that apply to any dataset (CLAUDE.md, hard rules 1 and 3): no record id, service name, commit or threshold is hard-coded. A service or object that is in neither the file's `context.services` nor `config/directory.yaml` is **kept and flagged as unknown** and stays in manual review; it is never mapped to a similar name. If the judges rename services, they must ship the directory in the file's `context.services` or you must edit `config/directory.yaml` (re-read when the file changes, no restart).

Only files ending in `.json` under the dataset folder are accepted; a path with `..` or a symlink out of the folder is refused (`400 invalid_path`). Verified: `file=../etc/passwd.json` -> `400 INVALID_INPUT`, `file=nope.json` -> `404 UNKNOWN_REFERENCE`.

## 2. The one key that selects the dataset

| Key | Where | Default | Meaning |
|---|---|---|---|
| `FIXTURES_DIR` | environment of the **API** process (`application.yml`: `ops.fixtures.dir`) | `fixtures` | The replay root. Absolute path recommended. A relative path is looked up in the working directory, then up to three parents. |

- **Read once, at startup.** Changing it needs an API restart. (The files inside the folder are read on every request, so adding or editing a file in the *current* folder needs no restart.)
- The **worker** does not need it: replay happens in the API; the worker only works from the database. *Run*: sweep scenario H (execution and measured verification) passed with a worker that had no `FIXTURES_DIR`.
- `CLOCK_MODE=fixture` (default): "now" is the file's `context.decision_time`, else `window.end`, so a dataset with other dates works without touching the wall clock. Leave it as is.
- Other settings do not select data: `DIRECTORY_PATH` (service directory, only the fallback described above), `SLO_PATH` and the other `config/*.yaml` hold thresholds and are shared by every dataset.

## 3. Switching to the judges' folder at demo time

Assume the judges hand over `/path/to/judge-data` (same layout as `fixtures/`).

```bash
# 0. check the folder first (counts and arithmetic against the statement; optional)
python3 tools/check_fixtures.py --dir /path/to/judge-data      # exits non-zero on the first failed check (passed on seed 7)

# 1. restart the API with the new root (Postgres and the worker keep running)
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
FIXTURES_DIR=/path/to/judge-data SERVER_PORT=8080 \
  java -jar app/target/app-0.1.0-SNAPSHOT.jar --spring.profiles.active=api

# 2. confirm the API sees it
curl -s localhost:8080/scenarios | jq -r '.fixtures_dir'                       # must print /path/to/judge-data
curl -s localhost:8080/scenarios | jq -c '.scenarios[] | select(.scenario=="A") | {path,dataset_id,replayable}'

# 3. reset: wipes events, incidents, datasets, outbox, simulated cluster and the managed-config/ sandbox
curl -s -XPOST localhost:8080/admin/reset -H 'X-Actor: demo' -H 'X-Role: platform_engineer'

# 4. replay scenario A and read the result
curl -s -XPOST "localhost:8080/scenarios/replay?file=corrected/scenario-A.compact.json" | jq -c '{dataset_id,status,counts,directory_source,now}'
curl -s localhost:8080/scenarios/corrected-scenario-A/attribution | jq '{incident_id, incident_status, summary: .attribution.summary}'
curl -s localhost:8080/incidents/INC-0001 | jq '{severity, severity_reason, indicator}'
```

Notes:

- If you start the API from an IDE, put `FIXTURES_DIR` in the run configuration's environment. If you use the nginx LB (`stack/lb`), restart **both** API instances with the same value; each instance reads its own environment.
- `file=` is relative to the dataset folder (a leading `fixtures/` is stripped, which is harmless; use the plain relative path).
- The dataset id is the file path without `.json` and `.compact`, with `/` replaced by `-`: `corrected/scenario-A.compact.json` -> `corrected-scenario-A`, `scenario-A.compact.json` -> `scenario-A`. Both can be loaded side by side.
- **Reset before every dataset change.** Replaying the same file with the same content answers `unchanged`; changed content for the same path is replaced in one transaction, but incidents already opened from the old content stay in the event store. `INC-0001` from an earlier run would otherwise be shown.
- `scripts/demo-prepare.sh` does steps 3, 4 and an agent run in one go: `BASE=http://localhost:8080 scripts/demo-prepare.sh` (set `READING=` if the folder uses another subfolder than `corrected`). It does not restart the API, so do step 1 yourself.

### Replay through the UI (Scenario Runner)

1. Start the console on the API that reads the new folder: `cd frontend && VITE_USE_MOCKS=false VITE_API_BASE=http://localhost:8080 npm run dev` (open `http://localhost:5173`; plain `npm run dev` is mock mode and shows fake data).
2. **Scenario Runner**: the *Fixture files* card shows the dataset folder in its header (the `fixtures_dir` from the API). That path is the proof that the console is on the judges' data.
3. Click **Run scenario A end to end** (replays `corrected/scenario-A.compact.json`, then opens the incident in the Guided view), or open *More scenarios* and press **Replay** on any row.
4. The reset has no button: run step 3 of the list above in a terminal before you start, then reload the page.

*Run*: with the console on port 5174 and the API on a seed-7 folder, the card showed the temp folder path, the button's tooltip read "Replays corrected/scenario-A.compact.json, then opens the incident", and one click opened `INC-0001` (`SEV-1`, `ATTRIBUTED`, cause `DestinationRule ledger-service`).

### Bulk check of the whole dataset

`scripts/sweep.sh` replays A-H through the real API and compares with `tests/acceptance/cases-part1.json`. Point it at the judge folder on both sides: the API's `FIXTURES_DIR` and the script's `FIXROOT`:

```bash
BASE=http://localhost:8080 FIXROOT=/path/to/judge-data scripts/sweep.sh     # resets the platform first; needs the worker for H
```

`scripts/prove-no-hardcoding.sh b` does the same on a regenerated seed **with every evidence id and the scenario A commit renamed**. Expectations in `cases-part1.json` are the organisers' numbers for the shipped data: if the judges change counts, expect the sweep's *expected* column to disagree while the pipeline itself is fine; read the observed column.

### Load from the UI

No restart and no `FIXTURES_DIR` needed. Open **Scenario Runner**, choose the role **Platform engineer** (other roles see the control disabled with a hint), type the absolute path of the dataset folder in **Dataset folder**, and click **Load**. The API checks the folder (readable, `index.json`, every file it lists), resets all state like `/admin/reset`, and switches. The active folder is shown above the file list, and a green message gives the number of scenario files found. A problem (missing folder, no `index.json`, a listed file missing) is shown in plain words and nothing changes. The same call over HTTP is `POST /admin/dataset {"path": "..."}` (see `docs/API-CONTRACT.md`). The choice lasts until the next switch or a restart, which goes back to `FIXTURES_DIR`.

## 4. Labels when the post-fix telemetry is missing

Scenario A's file has no requests after the change. The platform does not invent a recovery without saying so:

| Where | What you see |
|---|---|
| `GET /incidents/INC-0001/remediation` `.labels` (also `.remediation.labels` in `GET /incidents/INC-0001`) | `remediation: "implemented (git)"` (the default adapter; with `REMEDIATION_ADAPTER=simulated` the remediation label differs, *not run*), `controller: "simulated"`, `verification: "simulated (RECOVERED)"` |
| `verification` object | `method: "simulated"`, `post_window.rows: 0`, `after.total: 0`, `after.burn_rate: 0.2` (the labelled profile in `config/verification.yaml`: residual error rate 0.0002), `cause_removed: true` |
| Verification note | "recovery verified (simulated): burn 0.20x after the change, below 1.00x; the cause is removed and the symptom resolved (simulated); closure by a human is next" |
| Console | The Guided view's *Fixed and verified* banner carries the same three labels: **remediation**, **controller**, **verification: simulated**. |
| Incident status | `VERIFYING`, never `RESOLVED`: only a human closes it. |

What changes with other data:

- **Post-change rows exist** (scenario H in the shipped data, also seed 7): `method: "measured"`; the burn is recomputed from the stored rows; result `RECOVERED` or `NOT_RECOVERED`. In seed 7, H gave measured `NOT_RECOVERED` (18,000 of 18,000 failed, burn 1000x), incident `ESCALATED`, one action, no loop.
- **Too little data and the simulated profile off or the cause not removed**: `INSUFFICIENT_DATA`, event `verification_inconclusive`, "nothing is claimed either way" (code path in `core/verify/Verifier.java` and the text in `config/verification.yaml`; *not run*).
- Telemetry sources that are absent from a file simply do not produce evidence: nothing is fabricated; the pipeline records the reason and, on a failure, routes the incident to `NEEDS_REVIEW` (CLAUDE.md rule 10). *Not run* with a deliberately damaged file.

## Tested (seed 7)

Dataset: `python3 tools/make_fixtures.py --seed 7 --out <temp>/judge-data` (39 MB; the request rows and latencies differ from the default seed). The shipped app jar, rebuilt with `./mvnw -q package -DskipTests` on JDK 21, was started on port 8031 with `FIXTURES_DIR=<temp>/judge-data` and a **separate scratch database** (`DB_NAME=chabagan_newdata`), so the API on 8080 and its data were untouched.

| Step | Result |
|---|---|
| `GET /scenarios` | `fixtures_dir` = the temp folder; A listed as `corrected/scenario-A.compact.json` and `scenario-A.compact.json` |
| `POST /admin/reset` | `reset: true`, `next_incident_id: INC-0001` |
| `POST /scenarios/replay?file=corrected/scenario-A.compact.json` | `corrected-scenario-A`, `loaded`, 30,000 request rows, 3 config revisions, `directory_source: fixture` |
| Attribution | `ATTRIBUTED`: `DestinationRule/ledger-service`, `maxConnections` 200 -> 20 and `http1MaxPendingRequests` 1024 -> 10, **commit `a41f9c2`** |
| Indicator | 4,260 of 30,000 failed (14.2%), **burn 142.0x**, `SEV-1` |
| **Incident status** | **`ATTRIBUTED`** after replay + attribution; `AWAITING_APPROVAL` after Propose plan; `VERIFYING` after approve and run, with the labels in section 4 |
| `scripts/sweep.sh` A-H against that API | **145 passed, 0 failed**, 34 informational |

What this does **and does not** show: `make_fixtures.py` changes the seed-driven parts (which requests fail, latencies, noise); the scenario facts (the commit `a41f9c2`, the 4,260 failures, the object names) are fixed by the statement, so they are identical for seed 7. That the numbers come out the same on different rows is a real check; it is **not** a test against renamed ids. For renamed ids use `scripts/prove-no-hardcoding.sh b` (it renames the evidence ids and the commit sha, then runs the sweep).

Not run: a dataset with a different directory (`context.services` with other service names), a fixture with a missing or damaged section, the nginx LB with two instances on a custom folder.
