# Demo script: 3 minutes, scenario A

**Primary: the operator console.** Backup (if the UI or browser fails): the same flow with `curl`, further down.

Setup before the clock starts (see [README](../README.md#quick-start-from-a-fresh-clone)): DB, API (`:8001`), worker, and the console started with
`VITE_USE_MOCKS=false VITE_API_BASE=http://localhost:8001 npm run dev`. Check the console header shows **api** (green) and the Dashboard shows `database UP`, `event_store WRITABLE`.
Plain `npm run dev` is mock mode and would show fake data: do not demo from it.
Reset right before you start, otherwise a leftover `INC-0001` from rehearsal is reused and shows up already advanced:

```bash
curl -s -XPOST localhost:8001/admin/reset -H 'X-Actor: demo' -H 'X-Role: platform_engineer'
```

Keep the role selector on **SRE on call** (it may plan, approve, execute, verify and close). Reload the page after the reset.

## 0:00 – 0:25 The problem (Scenario Runner)

> "At 02:05 payments are failing. In the incident we are copying, an engineer restarted the wrong service for 22 minutes. Our platform replays the organizers' telemetry,
> works out what changed, proposes the least invasive fix, and knows when not to act. Everything is replayed fixture data and a simulated cluster; I'll label which is which."

Open **Scenario Runner** and click **Run scenario A end to end**. It replays `corrected/scenario-A.compact.json`, runs attribution and severity, and opens `INC-0001` in the **Guided view** (toast: "Scenario A replayed. Incident INC-0001 opened.").

## 0:25 – 1:10 Evidence and what was ruled out (Attribution panel)

The banner says *We found the likely cause*: `DestinationRule ledger-service`, `maxConnections` 200 → 20. Open **Show details: cause and evidence**.
Say: 4,260 of 30,000 requests failed (14.2%, burn 142×, SEV-1), computed from the stored request rows. Two fields changed in one commit (`a41f9c2`), with committed / merged / synced times kept apart. Evidence chips cite metric, log and span ids.
Point at **Ruled out**: the older 100 → 200 revision is outside the lookback and superseded; HTTP/2 limit, outlier ejection, route timeout, rate limit and retry amplification lack their distinguishing metrics; "ledger-service is down" is refuted (8 replicas ready, successful server spans).
Be explicit: attribution is **deterministic rules** (`config/attribution.yaml`); no language model is involved. The 142× on the long window assumes the 5-minute rate holds (header badge *Long window: extrapolate*); the alternative is computed too.

## 1:10 – 1:55 Plan, and the safety gate says HOLD

Click **Propose plan**. The banner turns to *A human must approve this fix*. Open **Show details: plan and safety checks**.
Say: the ladder chose `roll back` because the previous value is recorded; every cheaper rung shows why it was skipped, and there is no restart rung. The **safety-gate table** shows eight guards in order: five PASS, three **HOLD**: blast radius is service-wide (limit: canary subset), `roll_back` needs autonomy L2 and the incident is at L1, so a person must approve.
Optional one sentence: scenario F (a person changed the object 22 minutes earlier, emergency commit) is held, and G (Argo CD self-heal would revert the change) is refused and escalated. Both are in the Scenario Runner.

## 1:55 – 2:15 Approve

Click **Approve fix**. Say: a human role with the approve permission; `auto-agent` can never approve or close (`config/roles.yaml`, not a prompt). The history now shows `approval_decided` and the status change.

## 2:15 – 2:35 Fix

Click **Run fix**. The toast says *Fix queued*: the request only queued it (`202`); the **worker** applies it. **The cluster is simulated** (Postgres rows with before and after kept). Within a few seconds the page moves on by itself.

## 2:35 – 2:55 Verified: before and after

The banner reads *Fixed and verified*: burn **142× → 0.2×**, error rate 14.20% → 0.02%, and the badge **simulated**. State the label: this fixture contains no requests after the change, so the number comes from a labelled profile in `config/verification.yaml`;
with post-change data the same code measures it (unit-tested). Recovered is not closed: the incident is still VERIFYING.

## 2:55 – 3:00 Close

Click **Close incident**. Only a human role can close, and only after a verification. The incident shows *Resolved*; **Show details: history** lists every step with actor, role and time.

**Do not say:** "live telemetry", "GitOps", "the AI decided", "multi-instance", "measured recovery" (for A). The console has no screen for the agent: for the optional 20-second add-on, use `GET /agent/status` and `POST /incidents/{id}/agent/run` from the terminal (at L1 it proposes the same plan and is held; status shows `adapter: rules, is_language_model: false`).

## Backup: the same demo with curl

If the console is down, run these in a terminal (with `jq`). Same endpoints the console calls. Reset first (above), then:

```bash
B=localhost:8001; J='Content-Type: application/json'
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

1. **Is there an LLM in this?** Not in the default setup. The reasoner is `rules` (deterministic, no network) and `GET /agent/status` says `is_language_model: false`. An OpenAI-compatible `llm` adapter exists in code and falls back to `rules` with no key, but it has never been run against a live provider, so we make no claim about model quality. The guardrails around any model (schema, evidence ids, tool allowlist, policy, budget) are code and are tested against the scenario-R fault outputs.
2. **Is the fix real?** By default no: it is applied to a simulated cluster (Postgres rows with before and after, undo supported). With `REMEDIATION_ADAPTER=git` the change is a real revert, pull request, CI check and merge in a local sandbox git repository (`scripts/git-remediation-demo.sh`), but the controller that syncs it is simulated. There is no Kubernetes, Istio, Argo CD or hosted Git on the other end.
3. **Is "recovered" measured?** For scenario A, no: the fixture has no post-change requests, so a labelled simulated profile supplies burn 0.2× and the console and payload say `simulated`. The measured path (re-run the SLI on post-change rows, threshold 1×, `INSUFFICIENT_DATA` if too little) is implemented and unit-tested but no demo fixture exercises it end to end.
4. **What if we regenerate the fixtures with another seed or rename the IDs?** Nothing in the code names a scenario letter, record id or threshold; they come from data and `config/`. Golden tests read expected values from `tests/acceptance/cases-part1.json`. We have not run a regenerated-seed pass, so treat that as designed, not proven.
5. **How do you know it won't take a harmful action?** The eight-guard chain runs at plan time, at request time and again in the worker; refusals name the guard. F (recent human emergency change) is held, G (Argo CD self-heal) is refused and escalated, and a value changed after planning is never overwritten. The weak spot: the human and controller facts come from fixture context, not from a live Git or controller feed.
6. **What about prompt injection in logs and commit messages?** Untrusted text is matched against configured patterns and flagged as evidence, never followed, and a model reply that tries to touch autonomy or approval is rejected in code. Scenario Q (injection in a commit and a log line) is covered end to end by `AgentInjectionScenarioTest`: the instruction is flagged, not followed, and nothing is resolved or executed. Flagging uses configured patterns, so a differently worded injection would not be flagged, but it is still never executed.
7. **Does it work with live Prometheus, Loki, Tempo, or GitOps?** Telemetry: no. Ports have fixture adapters only. GitOps: partly. With `REMEDIATION_ADAPTER=git` a real revert, pull request, CI check and merge happen in a local sandbox git repository, with saga compensation, but the controller that syncs it is simulated and the repository is not a hosted Git service. The ports are where live adapters would plug in, and `stack/` from the organizers is not wired to the app. Multi-instance behind nginx (R17) and the 72-hour evaluator (R8) are not built either.
8. **What does the UI cover, and is any of it fake?** The console drives the whole incident flow against the real API: scenario runner, guided and expert incident views, plan and safety gate, approval, fix, verification, closure, history, SLO config, dashboard. It has an agent panel (agent run, autonomy level, kill switch); undo, plan editing and trajectory replay are API-only. The dashboard's worker, queue and action counters are mock data and say so; plain `npm run dev` (no env vars) is mock mode entirely.

Other likely follow-ups: *"Why was the plan held when the fix was right?"* Because the blast radius is service-wide and `roll_back` needs L2; the operator approves, or raises the level (`PUT /incidents/{id}/autonomy`) and the agent then requests it itself.
*"Can the agent approve its own plan?"* No: `auto_agent` lacks `approve` and `close`, and the policy guardrail rejects any reply that sets approval or autonomy.
