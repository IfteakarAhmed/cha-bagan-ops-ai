# Demo script: 5 minutes, scenario A

**Primary: the operator console** (`VITE_USE_MOCKS=false VITE_API_BASE=http://localhost:8080 npm run dev`, then `http://localhost:5173`). One terminal window stays open beside it for the pull request (the console has no pull-request panel yet). Backup if the UI or browser fails: the curl flow further down.
Plain `npm run dev` is mock mode and shows fake data: never demo from it.

## Before the clock starts (about 2 minutes, once)

Demo defaults: `config/agent.yaml` has `reasoning.adapter: rules` (deterministic, **no language model**); `application.yml` has `REMEDIATION_ADAPTER` default `git` (real local git repository, simulated GitOps controller). The local model (Ollama, `qwen2.5:7b-instruct`) stays configured and is shown in the optional **AI segment** at the end, never in the main 5 minutes.

```bash
docker compose up -d db
# API on 8080 (the console and the script point here; or run the nginx LB of stack/lb in front of 8001/8002 and keep BASE=http://localhost:8080)
SERVER_PORT=8080 java -jar app/target/app-0.1.0-SNAPSHOT.jar &
java -jar app/target/app-0.1.0-SNAPSHOT.jar --spring.profiles.active=worker &                  # worker health on :8003
scripts/demo-prepare.sh        # checklist: Postgres, API, worker, kill switch off, adapter rules; then reset, replay A, run the agent once
```

`demo-prepare.sh` must end **GREEN** (about 1 s for the agent run). It leaves `INC-0001` attributed, with a plan `PLAN-001` proposed by the agent, in status **AWAITING_APPROVAL**, and no `ai_assessment` events (correct: no model is involved). Any red line: fix it before you start; `scripts/demo-prepare.sh --check` re-checks without touching data. Reload the console after the script ran. Role selector: **SRE on call**.

## The 5-minute click path

| Time | Click | Say |
|---|---|---|
| 0:00 | **Incidents**, open **INC-0001** (Guided view) | "At 02:05 payments are failing. In the incident we copy, an engineer restarted the wrong service for 22 minutes. Everything here is replayed fixture data; I label what is real, simulated and measured." |
| 0:30 | **Show details: cause and evidence** | "Cause: `DestinationRule ledger-service`, `maxConnections` 200 to 20 and `http1MaxPendingRequests` 1024 to 10, one commit. 4,260 of 30,000 requests failed, burn 142x, SEV-1, from the stored request rows. Evidence chips cite a metric, a log and a span. **Ruled out** lists what was checked and why it was dropped. Attribution is deterministic rules." |
| 1:15 | The **Agent** panel (adapter badge: **rules**) | "The reasoner here is the deterministic rules adapter: no language model is involved in this run, and every number and reading is reproducible. The model adapter is the same port, advisory only, and I show it at the end if there is time. Guardrails are code: schema, evidence ids, tool allowlist, policy, budget; the agent cannot approve." |
| 2:00 | **Show details: plan and safety checks** | "The ladder chose roll back; there is no restart rung. Eight guards, in order. Three HOLD: service-wide blast radius, roll back needs L2 and the incident is at L1, so a person approves. The agent cannot approve." |
| 2:40 | **Approve fix**, then **Run fix** | "Approval is a human role. Run fix only queues (202); the worker applies it." |
| 3:00 | Terminal: `curl -s localhost:8080/incidents/INC-0001/remediation \| jq -r '.labels, .pull_requests[0] \| (.id, .branch, .status, .diff, .ci.passed)'` | "A real pull request in a real git repository: branch `revert/INC-0001-...`, `git revert` of the blamed commit, CI (schema, bounds, secrets) passed, merged only because CI passed and a person approved, then the simulated GitOps controller applied it. Nothing wrote to the live config directly." |
| 3:45 | Back to the console: the banner *Fixed and verified* | "Labels, side by side: **remediation: implemented (git)**, **controller: simulated**, **verification: simulated**: this fixture has no requests after the change, so the 0.2x comes from a labelled profile. With post-change data the same code measures it (scenario H does: measured, not recovered, escalated, no loop)." |
| 4:30 | **Close incident**, then **Show details: history** | "Only a human closes, and only after verification. History lists every step with actor, role and time, including `pr_opened`, `ci_passed`, `pr_merged`, `sync_applied`." |
| 5:00 | stop | |

Optional 20 seconds if time is left: in the terminal, `scripts/git-remediation-demo.sh --fail-ci` shows the compensation path (CI fails, the pull request is closed, the branch deleted, the incident escalated). It starts its own API and worker on other ports and resets the data, so run it only after the main demo.

**Do not say:** "live telemetry", "real Kubernetes/Argo", "the AI decided", "the AI found the cause" (attribution is rules), "measured recovery" (for A), "multi-instance".

## AI segment (optional, after the main 5 minutes, about 2 minutes)

A separate run on the local model. **Honest wording: the model is `qwen2.5:7b-instruct`, running locally on this machine through Ollama; it is advisory only; the rules decide; the language-model adapter never raises autonomy, approves or executes anything.**

Setup (the run takes **30 to 45 s on CPU**: start it before you talk, or have it ready):

1. Edit `config/agent.yaml`: `reasoning.adapter: llm` (the `llm:` block already points at `http://localhost:11434/v1`, model `qwen2.5:7b-instruct`).
2. Restart the API with a placeholder key (the adapter wants the variable, Ollama ignores the value), keep the worker running:
   ```bash
   LLM_API_KEY=local-no-key SERVER_PORT=8080 java -jar app/target/app-0.1.0-SNAPSHOT.jar &
   ```
3. `scripts/demo-prepare.sh --ai` : checks that the adapter in use is `llm` and Ollama has the model, resets, replays A, runs the agent once, and prints for each of the three tasks (`intent_assessment`, `failure_mode_reading`, `operator_narrative`) the model's reading next to the rules' reading, the comparison, and the latency. `curl -s localhost:8080/agent/status | jq .adapter` should say `in_use: llm, is_language_model: true`.

What to show: reload the console; open **INC-0001**; the panel **What the AI read (advisory only, the rules decide)** shows the three `ai_assessment` events beside the rules' reading (in the console, or `curl -s localhost:8080/incidents/INC-0001/timeline | jq '.events[] | select(.type=="ai_assessment") | .payload | {task, model_reading, rules_reading_value, comparison, latency_ms, decision_authority}'`).

There are two possible outcomes, and both are correct behaviour:

- **Model and rules agree** (the script prints `agree`; incident `AWAITING_APPROVAL`): say "the model's reading matches the rules; it is stored beside them and changes nothing". The click path can continue from approval as above.
- **Model and rules disagree**, typically `intent_assessment`: model `probable_mistake` against rules `deliberate_mitigation` (the script prints `NEEDS_REVIEW`): this is the **guardrail working**, not a failure. Say "when a language model disagrees with the rules the platform does not pick a side: both readings are kept as evidence, the rules' result stays in force, **planning is refused** and the incident goes to `NEEDS_REVIEW` for a human to decide". Show the refusal: `curl -s -XPOST -H 'X-Actor: demo' -H 'X-Role: sre_oncall' -H 'Content-Type: application/json' -d '{}' localhost:8080/incidents/INC-0001/plans | jq -c '{error,message}'` answers `INVALID_TRANSITION ... NEEDS_REVIEW`. A person then decides; there is no button that lets the model override.

The outcome is **not predictable**: on this machine the model disagreed with the rules in 4 consecutive runs earlier in this preparation session and agreed in the next 7 runs, with the same data and `temperature: 0`. Do not promise either outcome; prepare to narrate both. Do not claim the model "found" the cause (the attribution is rules) or "decided" anything.

If Ollama is slow or down: `scripts/demo-prepare.sh --ai` goes red (adapter in use is not `llm`, or Ollama does not answer, or no `ai_assessment` events). Skip the segment. The circuit breaker sends calls to rules after 3 failures for 60 s and records `adapter_fallback`; do not rely on it live.

Back to the default path afterwards: set `adapter: rules` (re-read on change, no restart needed in this direction), then `scripts/demo-prepare.sh` (GREEN) resets everything.

Not rehearsed in a browser: the click path was written from the console's button labels and checked against the API with the same calls (approve, run, remediation, closure ran green on a live API with the rules adapter); walk it once in the UI before presenting.

## If the judges bring their own data

Switching the demo to a judge-supplied folder takes a restart, a reset and a replay: set `FIXTURES_DIR=/path/to/judge-data` on the API, restart it, `POST /admin/reset`, then **Run scenario A end to end** (the *Fixture files* card shows the folder in use) or the replay curl below. Exact steps, folder layout and what the labels say: [NEW-DATA.md](NEW-DATA.md). Tested on a seed-7 dataset: same commit `a41f9c2`, burn 142x, `SEV-1`, status `ATTRIBUTED`, sweep A-H 145 passed. Do the restart before the 5 minutes start; `demo-prepare.sh` does not restart the API.

## Backup: the same demo with curl

If the console is down, run these in a terminal (with `jq`). Same endpoints the console calls. Reset first (above), then:

```bash
B=localhost:8080; J='Content-Type: application/json'
curl -s -XPOST "$B/scenarios/replay?file=corrected/scenario-A.compact.json" | jq -c '{dataset_id,reading,counts}'
curl -s "$B/scenarios/corrected-scenario-A/attribution" | jq '{incident_id, incident_status,
  cause: .attribution.summary, fields: .attribution.fields, ruled_out: [.attribution.ruled_out[] | {candidate, reason}]}'
curl -s $B/incidents/INC-0001 | jq '{severity, severity_reason}'
curl -s -XPOST $B/incidents/INC-0001/plans -H "$J" -H 'X-Actor: auto-agent' -H 'X-Role: auto_agent' -d '{}' \
  | jq '{status, verdict, approval_required_for, approver_roles, action: .plan.actions[0] | {action, target, ladder_level, blast_radius}, holds}'
curl -s -XPOST $B/incidents/INC-0001/actions -H "$J" -H 'X-Actor: sre-demo' -H 'X-Role: sre_oncall' \
  -d '{"plan_id":"PLAN-001","action_id":"ACT-001","action":"roll_back","target":"DestinationRule/ledger-service","idempotency_key":"k1"}' | jq -c '{error,message}'   # 409 APPROVAL_MISSING
curl -s -XPOST $B/incidents/INC-0001/approvals -H "$J" -H 'X-Actor: sre-demo' -H 'X-Role: sre_oncall' -d '{"plan_id":"PLAN-001","decision":"approve"}' | jq -c '{status,transitions}'
curl -s -XPOST $B/incidents/INC-0001/actions -H "$J" -H 'X-Actor: sre-demo' -H 'X-Role: sre_oncall' \
  -d '{"plan_id":"PLAN-001","action_id":"ACT-001","action":"roll_back","target":"DestinationRule/ledger-service","idempotency_key":"k1"}' | jq -c '{action_status, outcome: .outcome.result}'   # 202 QUEUED
sleep 2; curl -s $B/incidents/INC-0001/actions/ACT-001 | jq '{status, attempts, simulated: .outcome.simulated, changes: .outcome.changes}'
curl -s $B/incidents/INC-0001 | jq '.verification | {method, status, before, after, threshold_burn_below, cause_removed, symptom_resolved, reason}'
curl -s -XPOST $B/incidents/INC-0001/closure -H "$J" -H 'X-Actor: maya' -H 'X-Role: eng_manager' -d '{"recovery":"Rolled back the DestinationRule"}' | jq -c '{status, budget_consumed_percent}'
curl -s $B/incidents/INC-0001/timeline | jq '.events | length'
```

Re-sending the action request with the same `idempotency_key` returns `200` with `replayed: true` and no second effect (the curl-only proof of idempotency).

## Likely judge questions, honest answers

1. **Is there an LLM in this?** Yes, optional and advisory only. The demo default is the deterministic rules adapter; in the AI segment a local Ollama `qwen2.5:7b-instruct` reads logs, judges commit intent and writes the narrative beside the rules' reading, and the rules decide everything (a disagreement ends in `NEEDS_REVIEW`). `GET /agent/status` shows `is_language_model: true` only when the model is actually answering, and `adapter_fallback` events record when rules answered instead. We make no claim about model quality beyond what the recorded events show. The guardrails around any model (schema, evidence ids, tool allowlist, policy, budget) are code and are tested against the scenario-R fault outputs.
2. **Is the fix real?** Partly, and labelled. With the git adapter (demo default) the change is a real branch, `git revert`, pull request record, CI run and merge in a real local git repository; the GitOps controller that applies it is simulated (a pointer file), and there is no Kubernetes or Istio. With `REMEDIATION_ADAPTER=simulated` it is Postgres rows. Cluster rungs such as circuit-break stay simulated either way.
3. **Is "recovered" measured?** For scenario A, no: the fixture has no post-change requests, so a labelled simulated profile supplies burn 0.2× and the console and payload say `simulated`. The measured path (re-run the SLI on post-change rows, threshold 1×, `INSUFFICIENT_DATA` if too little) is implemented and unit-tested but no demo fixture exercises it end to end.
4. **What if we regenerate the fixtures with another seed or rename the IDs?** Nothing in the code names a scenario letter, record id or threshold; they come from data and `config/`. Golden tests read expected values from `tests/acceptance/cases-part1.json`. We ran one regenerated-seed pass (`--seed 7`, [NEW-DATA.md](NEW-DATA.md)): scenario A gave the same cause, commit and burn on different rows, and the A-H sweep passed 145 of 145. Renamed ids are covered by `scripts/prove-no-hardcoding.sh b`, which I did not run for this note, so renamed ids are designed and scripted, not shown here.
5. **How do you know it won't take a harmful action?** The eight-guard chain runs at plan time, at request time and again in the worker; refusals name the guard. F (recent human emergency change) is held, G (Argo CD self-heal) is refused and escalated, and a value changed after planning is never overwritten. The weak spot: the human and controller facts come from fixture context, not from a live Git or controller feed.
6. **What about prompt injection in logs and commit messages?** Untrusted text is matched against configured patterns and flagged as evidence, never followed, and a model reply that tries to touch autonomy or approval is rejected in code. This is tested on a planted attributed dataset; scenario Q itself is declined by our attribution, so it does not reach the agent end to end.
7. **Does it work with live Prometheus, Loki, Tempo, or GitOps?** No. Telemetry ports have fixture adapters only. Git-PR remediation with saga compensation exists but against a local sandbox repository, not a hosted Git service. The ports are where those adapters would plug in, and `stack/` from the organizers is not wired to the app. Multi-instance behind nginx (R17) and the 72-hour evaluator (R8) are not built either.
8. **What does the UI cover, and is any of it fake?** The console drives the whole incident flow against the real API: scenario runner, guided and expert incident views, plan and safety gate, approval, fix, verification, closure, history, SLO config, dashboard. It has no screens for the agent run, autonomy level, kill switch, undo, plan editing or trajectory replay (those are API-only). The dashboard's worker, queue and action counters are mock data and say so; plain `npm run dev` (no env vars) is mock mode entirely.

Other likely follow-ups: *"Why was the plan held when the fix was right?"* Because the blast radius is service-wide and `roll_back` needs L2; the operator approves, or raises the level (`PUT /incidents/{id}/autonomy`) and the agent then requests it itself.
*"Can the agent approve its own plan?"* No: `auto_agent` lacks `approve` and `close`, and the policy guardrail rejects any reply that sets approval or autonomy.
