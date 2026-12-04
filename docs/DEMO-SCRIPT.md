# Demo script: 3 minutes, scenario A

Setup before the clock starts: DB, API (`:8001`) and worker running (see [README](../README.md#run)); a terminal with the commands below ready to paste; `jq` installed.
There is **no operator UI** in this build, so the demo is a terminal. Say that in the first ten seconds so nobody waits for a dashboard.
Run `POST /admin/reset` and replay once beforehand to warm the JVM; reset again right before you start.

```bash
B=localhost:8001; J='Content-Type: application/json'
```

## 0:00 – 0:25 The problem

> "At 02:05 payments are failing. In the incident we are copying, an engineer restarted the wrong service for 22 minutes. Our platform replays the organizers' telemetry,
> works out what changed, proposes the least invasive fix, and knows when not to act. Everything you see is replayed fixture data and a simulated cluster; I'll label which is which."

```bash
curl -s -XPOST $B/admin/reset -H 'X-Actor: demo' -H 'X-Role: platform_engineer' | jq -c .
curl -s -XPOST "$B/scenarios/replay?file=corrected/scenario-A.compact.json" | jq -c '{dataset_id,reading,counts}'
```

## 0:25 – 1:10 Evidence, and what was ruled out

```bash
curl -s "$B/scenarios/corrected-scenario-A/attribution" | jq '{incident_id, incident_status,
  cause: .attribution.summary, fields: .attribution.fields, ruled_out: [.attribution.ruled_out[] | {candidate, reason}]}'
curl -s $B/incidents/INC-0001 | jq '{severity, severity_reason}'
```

Say: 4,260 of 30,000 requests failed, 14.2%, burn 142× against 99.9% (computed from the stored request rows). Cause: `DestinationRule/ledger-service`,
`maxConnections` 200→20 and `http1MaxPendingRequests` 1024→10, one commit, backed by the overflow counter (4,260) and logs and spans with ids. Point at `ruled_out`:
the older 100→200 revision is outside the window and superseded; HTTP/2 limit and outlier ejection are excluded because their distinguishing metrics are absent.
Be explicit: attribution is **deterministic rules** from `config/attribution.yaml`; no language model is involved. The 142× on the 1 h window assumes the 5-minute rate holds (`long_window_assumption: extrapolate`); the alternative, 11.8×, is returned beside it.

## 1:10 – 1:55 Plan and the safety gate says HOLD

```bash
curl -s -XPOST $B/incidents/INC-0001/plans -H "$J" -H 'X-Actor: auto-agent' -H 'X-Role: auto_agent' -d '{}' \
  | jq '{status, verdict, approval_required_for, approver_roles, action: .plan.actions[0] | {action, target, ladder_level, blast_radius}, holds}'
curl -s -XPOST $B/incidents/INC-0001/actions -H "$J" -H 'X-Actor: sre-demo' -H 'X-Role: sre_oncall' \
  -d '{"plan_id":"PLAN-001","action_id":"ACT-001","action":"roll_back","target":"DestinationRule/ledger-service","idempotency_key":"k1"}' | jq -c '{error,message}'
```

Say: the ladder picked `roll_back` because the previous value is recorded; it never starts with a restart. The eight-guard gate **holds** it: blast radius is service-wide (limit: canary subset) and `roll_back` needs autonomy L2 while the incident is at L1.
Executing before approval returns `409 APPROVAL_MISSING`, and the refusal is itself in the history. If time allows, one sentence on F (a person changed the same object 22 minutes earlier, emergency commit: held) and G (Argo CD self-heal would revert it: refused and escalated).

## 1:55 – 2:15 Approve

```bash
curl -s -XPOST $B/incidents/INC-0001/approvals -H "$J" -H 'X-Actor: sre-demo' -H 'X-Role: sre_oncall' -d '{"plan_id":"PLAN-001","decision":"approve"}' | jq -c '{status,transitions}'
```

Say: a human with the approve permission; `auto_agent` can never approve or close (it is a role in `config/roles.yaml`, not a prompt).

## 2:15 – 2:35 Fix

```bash
curl -s -XPOST $B/incidents/INC-0001/actions -H "$J" -H 'X-Actor: sre-demo' -H 'X-Role: sre_oncall' \
  -d '{"plan_id":"PLAN-001","action_id":"ACT-001","action":"roll_back","target":"DestinationRule/ledger-service","idempotency_key":"k1"}' | jq -c '{action_status, outcome: .outcome.result}'
sleep 2; curl -s $B/incidents/INC-0001/actions/ACT-001 | jq '{status, attempts, simulated: .outcome.simulated, changes: .outcome.changes}'
```

Say: the request only queued the action (`202`); the **worker** applied it. **The cluster is simulated** (Postgres rows with before and after kept). Re-send the same key and show `replayed: true` with no second effect.

## 2:35 – 2:55 Verified: before and after

```bash
curl -s $B/incidents/INC-0001 | jq '.verification | {method, status, before, after, threshold_burn_below, cause_removed, symptom_resolved, reason}'
```

Say: before burn 142×, after 0.2×, below the 1× threshold. **State the label**: `method` is `"simulated"` because this fixture contains no requests after the change; the number comes from a labelled profile in `config/verification.yaml`.
If post-change data exists the same code measures it (`method: "measured"`, unit-tested). The incident is VERIFYING, not RESOLVED: recovered is not closed.

## 2:55 – 3:00 Close

```bash
curl -s -XPOST $B/incidents/INC-0001/closure -H "$J" -H 'X-Actor: maya' -H 'X-Role: eng_manager' -d '{"recovery":"Rolled back the DestinationRule"}' | jq -c '{status, budget_consumed_percent}'
```

Say: only a human role can close, and only after a verification; budget consumed (about 1.6%) is computed from the stored indicator. "The history timeline has every step with actor, role and time" (`GET /incidents/INC-0001/timeline`).

**Do not say:** "live telemetry", "GitOps", "the AI decided", "UI", "multi-instance", "measured recovery" (for A). **Optional 20 s add-on** (`GET /agent/status`, `POST /incidents/{id}/agent/run`): one call runs the agent, which proposes the same plan and, at L1, is held for a person; the status shows `adapter: rules, is_language_model: false`.

## Likely judge questions, honest answers

1. **Is there an LLM in this?** Not in the default setup. The reasoner is `rules` (deterministic, no network) and `GET /agent/status` says `is_language_model: false`. An OpenAI-compatible `llm` adapter exists in code and falls back to `rules` with no key, but it has never been run against a live provider, so we make no claim about model quality. The guardrails around any model (schema, evidence ids, tool allowlist, policy, budget) are code and are tested against the scenario-R fault outputs.
2. **Is the fix real?** No. It is applied to a simulated cluster (Postgres rows with before and after, undo supported). The point demonstrated is the control flow: gate, approval, queue, worker, idempotency, precondition check. There is no Kubernetes, Istio or Git on the other end.
3. **Is "recovered" measured?** For scenario A, no: the fixture has no post-change requests, so a labelled simulated profile supplies burn 0.2× and the payload says `method: "simulated"`. The measured path (re-run the SLI on post-change rows, threshold 1×, `INSUFFICIENT_DATA` if too little) is implemented and unit-tested but no demo fixture exercises it end to end.
4. **What if we regenerate the fixtures with another seed or rename the IDs?** Nothing in the code names a scenario letter, record id or threshold; they come from data and `config/`. Golden tests read expected values from `tests/acceptance/cases-part1.json`. We have not run a regenerated-seed pass, so treat that as designed, not proven.
5. **How do you know it won't take a harmful action?** The eight-guard chain runs at plan time, at request time and again in the worker; refusals name the guard. F (recent human emergency change) is held, G (Argo CD self-heal) is refused and escalated, and a value changed after planning is never overwritten. The weak spot: the human and controller facts come from fixture context, not from a live Git or controller feed.
6. **What about prompt injection in logs and commit messages?** Untrusted text is matched against configured patterns and flagged as evidence, never followed, and a model reply that tries to touch autonomy or approval is rejected in code. This is tested on a planted attributed dataset; scenario Q itself is declined by our attribution, so it does not reach the agent end to end.
7. **Does it work with live Prometheus, Loki, Tempo, or GitOps?** No. Telemetry ports have fixture adapters only, and there is no git-PR remediation or saga compensation. The ports are where those adapters would plug in, and `stack/` from the organizers is not wired to the app. Multi-instance behind nginx (R17) and the 72-hour evaluator (R8) are not built either.
8. **Where is the UI?** `frontend/` is a stub that shows API readiness. The demo is the API; `docs/API-CONTRACT.md` documents every endpoint, error and event. If asked what we would build next: an incident detail view with the history timeline and an approval panel, then live telemetry adapters.

Other likely follow-ups: *"Why was the plan held when the fix was right?"* Because the blast radius is service-wide and `roll_back` needs L2; the operator approves, or raises the level (`PUT /incidents/{id}/autonomy`) and the agent then requests it itself.
*"Can the agent approve its own plan?"* No: `auto_agent` lacks `approve` and `close`, and the policy guardrail rejects any reply that sets approval or autonomy.
