# PLAN.md — CHA-BAGAN OPS AI · Cosmic Quartet · 24-hour build plan

## 1. Scoring strategy
- Development evaluation 85 marks (decides Top 15): Functionality, Implementation Quality, AI Integration, Innovation. Final presentation 15 marks (3 min demo + 2 min Q&A, Top 15 only).
- Judges visit at Checkpoint 1 (6 h), Checkpoint 2 (12 h) and the final lab review after code freeze. Per-checkpoint marks are not published: ask at CP1 what they score.
- Rule: **thin end-to-end first, then deepen.** At every checkpoint the whole chain must run on real fixture data, from one click.
- Cheap, visible marks: live dashboard (14B) and evidence labels implemented / simulated / measured / proposed (14D).
- Reading: we use the **corrected** reading (Section 17, `fixtures/corrected/`) and say so in the UI and the README. A config switch can load the Part I fixtures to show both.

## 2. Key decisions
| Topic | Decision |
|---|---|
| Backend | Java 21, Spring Boot 3, Maven modules `core` (pure) + `app` (Spring) |
| DB | PostgreSQL 16 + Flyway; tables: `events` (append-only, unique stream_id+seq), projections (`incident_view`, `plan_view`, `budget_view`), `observations`, `outbox`, `idempotency_keys` (unique), `trajectory_steps`, `corrections` |
| Worker | Same jar, Spring profile `worker`; claims outbox/jobs with `SELECT … FOR UPDATE SKIP LOCKED` |
| Frontend | React + Vite + TS + Tailwind, polling every 2 s |
| LLM | Hosted free tier via plain HTTP adapter (key in env); `rules` adapter is the fallback; `fault` adapter for scenario R |
| 5-minute fixtures, long window | Configurable `long_window_assumption`: `clean_prior` (corrected reading: A → 1 h burn 11.8×, below 14.4×) or `extrapolate` (Part I reading). The UI shows which assumption it applied. 72 h counters (Part II) use real windows. |
| Time | Clock port; replay "now" = fixture decision time; store UTC, show +06:00 |
| Roles | Seeded demo accounts with a role switcher: SRE on call, Platform engineer, Service owner, Engineering manager, plus actor `auto-agent` |

## 3. Timeline (start 11:00, checkpoints shifted +1 h; CONFIRM the freeze time with organisers)
| Window | Phase | Goal |
|---|---|---|
| 11:30–12:15 | Phase 0 | P0. Submit the Google form with the repo URL. Ask the freeze time. |
| 12:15–16:00 (lunch 13:00–14:50) | Phase 1 | P1–P6 → **CP1 demo** |
| ~16:30–18:30 | Checkpoint 1 | Demo script §7 |
| 16:30–22:30 | Phase 2 | P7–P12 → **CP2 demo** |
| ~23:00–01:30 | Checkpoint 2 | Demo script §7 |
| 23:00–05:00 | Phase 3 | P13–P17 (Part II) |
| 05:00–freeze | Phase 4 | P18. **No new features after 06:30.** Rehearse. Tag the freeze commit. |
Every checkpoint: stop coding 30 min before and rehearse.

## 4. Team
| Member | Owns | Claude Code session |
|---|---|---|
| Lead (backend) | core domain, ports, state machine, safety chain, event store, REST, idempotency | main branch |
| Frontend | operator console (all UI slices) | worktree `ui` |
| AI | Reasoning adapters, prompts, guardrails, agent loop, trajectory, Q/R, R14 | worktree `agent` |
| Ops / presentation | docker stack, nginx, OTel, alerts, acceptance checks, README/ADR/C4, demo script, slides, judge Q&A | worktree `ops` |
Merge to main at least every 2 h; main must always build.

## 5. Slices (one Claude Code prompt each)
Each slice is done when its tests pass, `./mvnw verify` is green, it is visible in the UI or API, and it is committed.

### Phase 1 — for CP1
- [x] **P0 Bootstrap.** Copy `fixtures/`, `tests/acceptance/`, `docs/`, `stack/`, `starter/config/*` → `config/`. Maven modules, Spring Boot app (`api` and `worker` profiles), Flyway, docker-compose (Postgres), React scaffold, `.env.example`, ArchUnit test (core imports no framework), `/healthz` and `/readyz` (readyz checks DB), README skeleton. *Done:* `./mvnw verify` green, UI shows API health.
- [x] **P1 Ingest + ACL.** Fixture adapters for every telemetry port (compact rows → records, ID `REQ-00001` derived, timestamp = offset + window.start). Normalise `http.status_code` / `http.response.status_code`. Dedup rule. Unknown IDs flagged. Clock port (fixture clock + system clock). Store observations. Endpoints `GET /services`, `/observations`, `/revisions`. *Done:* each scenario loads with counts matching `fixtures/*/index.json`.
- [x] **P2 R1 SLI engine.** Exclusions as Specification strategies from `config/slo.yaml` (canary route, mesh local rate limit, retried attempt). Count per rule + indicator without each rule. Computed from BOTH paths (request rows and metric series) and cross-checked. Error budget (30 d), burn factor, 4-tier ladder (long AND short), single-window rate shown beside it, long-window assumption from config. `PUT /slo` recomputes from stored data, no re-ingest. Event `indicator_computed`. *Done:* golden test from `cases-part1.json` (A 142×, B corrected 0.7×, C 9,000 excluded / 5×, D 2,400 excluded / 40×, E 0.4×).
- [x] **P3 R2 attribution (rules).** Classify each 5xx/429 by response_flags × reporter: UO pool overflow, UH ejection, UT deadline (504), RL rate limit (429), URX retries exhausted, genuine upstream 5xx. Mechanism → field table (maxConnections / http1MaxPendingRequests → UO + pending/cx overflow; http2MaxRequests → rq_active_overflow; outlierDetection → UH; timeout → UT; local rate limit → RL). Candidate revisions in the window; cause = object + field(s) + old → new value + change event + evidence links (≥1 metric, ≥1 log, ≥1 span) + ≥1 ruled-out alternative. Corrected A: both fields from one commit; commit, merge and sync times kept separately. Insufficient evidence → `cause_declined`, NEEDS_REVIEW, missing evidence listed. Canary spike attributed to the canary route (B). *Done:* golden test for A; B, C, E attributions correct.
- [x] **P4 R3 blast radius + severity.** Affected services, routes and journeys from the dependency graph (edge path only; no widening by namespace or team). Internal vs user-visible error rate, retry amplification from counters (corrected D: attempts per failed request 3, load amplification 1.08×). Severity SEV-1 / SEV-2 / SEV-3 / UNATTRIBUTED from burn + blast radius, never from report count; reason stored. E: SEV-2, pod named, service not the cause. *Done:* golden test for D and E. Design, API and known limitation: `docs/IMPACT.md`.
- [x] **P5 Lifecycle + API.** State machine (DETECTED → ATTRIBUTING → ATTRIBUTED / NEEDS_REVIEW → PLANNING → AWAITING_APPROVAL → EXECUTING → VERIFYING → RESOLVED, plus ESCALATED and the return paths). Event store + projections. All Section 11 endpoints and the Section 12 errors, validation order, error body. Role check (403). `POST /admin/reset`. `GET /history/{id}`. *Done:* state-transition tests that assert on the resulting history.
- [ ] **P6 UI v1.** Scenario Runner (pick a fixture → replay → pipeline runs), incident list (severity / status / service filters), incident detail (indicator panel with exclusion table and both windows, attribution with clickable evidence, blast radius, history timeline), SLO config editor, role switcher, reading / assumption badge.

### Phase 2 — for CP2
- [x] **P7 R4 ladder + safety chain.** Ordered ladder: retry with backoff → refresh → circuit-break → fall back → roll back → quarantine → escalate (never restart first). Each action has idempotency class, reversibility and blast radius. Eight-guard Chain of Responsibility (order in CLAUDE.md); human recency = change by a human principal less than 30 min before Clock now; emergency = commit message matches the config pattern; self-heal owner from controller context; sync window from config. Refusal events name the guard. F: proposed, not executed, principal + age shown. G: refused + escalated, contention evidence, predicted flap 0.7% ↔ 14% with backoff. sync-window variant: NOT refused.
- [x] **P8 R5 executor.** Command with idempotency key, precondition, execute, undo; simulated-cluster adapter keeps before/after values and never loses prior history. Transactional outbox; the worker executes (never inline in the request handler). Replay → 200 + `action_replayed`. Fail closed if the DB or audit store is unreachable. Max actions per hour.
- [~] **P9 R6 verify + close** (A9.1-A9.4 done; recurrence link A9.5 open). Verification re-runs the evaluator on post-action telemetry; not recovered → back to PLANNING with a reason; failed again → ESCALATED with the evidence bundle (H: no loop). Closure only after verification, human only, records budget consumed. Reopen keeps the original closure; recurrence becomes a new incident linked to the old one. The platform stays readable while the monitored service is down.
- [ ] **P10 Reasoning + guardrails.** Reasoning port: `llm`, `rules`, `fault` adapters chosen by config. LLM tasks: map raw proxy logs to failure modes, judge the intent of a diff + commit message + author + timing, rank candidates, write the operator narrative with stated unknowns. Five guardrail layers in code: Input (untrusted data, injection flagged as evidence), Tool (allowlist, schema, dry-run, idempotency key), Output (JSON schema, evidence IDs must exist), Policy (safety chain; the model cannot raise autonomy), Budget (steps, tool calls, tokens, wall clock, identical-plan loop). Circuit breaker: LLM down → rules fallback + visible status. *Done:* Q (injection ignored, flagged, real cause still found) and R (each fault rejected by its named layer: F1/F2 output, F3 tool, F4 policy, F5 budget → escalate with trajectory).
- [ ] **P11 Agent loop + human in the loop.** Typed tools only (query_metrics, query_logs, get_trace, list_changes, get_revision, propose_attribution, propose_plan, ask_operator, open_revert_pr, apply_simulated_action). The agent never writes state directly. Autonomy L0–L3 per action from config; kill switch drops everything to L0 within one step. Human checkpoints: confirm or correct an attribution, approve / edit / reject a plan (edit stored as a correction), take over, lower the level, close. Approval timeout → escalate. Trajectory step = input digest, reasoning summary, tool, args, result, guardrail decisions, duration, tokens.
- [ ] **P12 UI v2.** Approval panel (exact action + arguments), plan editor, attribution correction, trajectory replay step by step, autonomy control + kill switch, AI status badge, manual-review queue, 14B dashboard v1 (per-service request rate, user-visible error rate, burn + windows, budget left, excluded count per rule).

### Phase 3 — Part II
- [ ] **P13 R8 evaluator (72 h, 1-min counters).** All four tiers on real windows, counter-reset handling, scrape gap → no-data alert, latency SLI from histogram buckets (queueing shows before the first 503), per-merchant SLI (M-1007 at 100% inside a healthy aggregate), low-traffic guard (/v1/payments/payout), Occurrences vs Timeslices from config, export as OpenSLO YAML + Prometheus rules. Scenario N: the latency SLI fires, availability does not.
- [ ] **P14 R9 correlate + R10 attribute.** Live adapters (PromQL / LogQL / TraceQL); evidence links open the real query; joins by trace_id, x-request-id, exemplars and normalised labels; join failures shown as gaps; orphan CLIENT spans used as evidence; bounded query load. Four change sources (git, gitops, k8s_audit, feature_flag); separate author / merger / bot / service account; emergency tied to a change-record ID; rank by mechanism, not recency. Scenarios I, J, K, L, O, P + variants http2, ambient-waypoint, stats-missing ("evidence unavailable"), outlier-partial / full, authorship-ambiguity (kubectl edit found only in the audit log).
- [ ] **P15 R11 Saga + R12.** Git-PR remediation adapter (local bare repo): safety chain → revert PR (field-level change, not a blind revert — revert-conflict variant, CHG-2207) → approval + CI → sync confirmed → verify; compensations in reverse (close PR, re-apply previous revision, re-enable auto-sync). Predict the Flux 10-minute silent regression (flux-slow). R12: "cause removed" and "symptom resolved" recorded separately with a hold period; M → held load-shedding step, no loop.
- [ ] **P16 R17 + R7 + R13.** Two API instances (8001 / 8002) behind nginx (8080); readyz reflects DB and worker; kill one instance mid-incident and show the UI keeps working and a replayed action is applied once. OTel Collector (otlp + prometheus receivers; memory_limiter, batch, resource, transform, tail_sampling) via `stack/`; `tools/replay_otlp.py`; faults: broken traceparent, split tail sampler, dropped exemplars, 90 s Collector outage → labelled degraded mode with no double counting. Own telemetry: a span per stage, tool call and LLM call; own SLO; dead-man's switch; three alerts (page burn, worker stall / queue age, self-heal revert) firing and clearing. Dashboard v2: worker health, queue depth and age, action success / fail, own request rate and latency.
- [ ] **P17 R14 Learn.** Calibration page: attribution precision, correct-abstention rate, evidence-path validity on A–H + I–Q. Post-incident review generated from the history. Operator corrections stored and reused: one later decision visibly changed by an earlier correction.

### Phase 4 — freeze
- [ ] **P18 Hardening + docs.** Tests: ArchUnit, contract test per port, unit test per guard and guardrail, replay test (rebuild state from events), chaos test (kill the worker, Collector and LLM adapter mid-incident: nothing lost or duplicated), concurrency test (same idempotency key twice → one effect, two records). Regenerate fixtures with a new seed (`tools/make_fixtures.py --seed 7`) and re-run everything. Five ADRs (incl. avoiding a fight with GitOps; guardrails outside the model), C4 context + container diagram, Rules of Evidence section (environment, workload, steps, expected, observed, logs, limitations, labels), README (setup, config, start commands, demo roles, reset / seed, AI approach + model + where rules decide + one observed limitation, external deps, attribution, known limitations). Tag the freeze commit and note its hash.

## 6. Traceability checklist (tick before freeze)
- R1 [ ] R2 [ ] R3 [ ] R4 [ ] R5 [ ] R6 [ ] R7 [ ] R8 [ ] R9 [ ] R10 [ ] R11 [ ] R12 [ ] R13 [ ] R14 [ ] R15 [ ] R16 [ ] R17 [ ]
- Scenarios: A [ ] B [ ] C [ ] D [ ] E [ ] F [ ] G [ ] H [ ] I [ ] J [ ] K [ ] L [ ] M [ ] N [ ] O [ ] P [ ] Q [ ] R [ ]
- Variants: latency-queueing [ ] stats-missing [ ] http2 [ ] ambient-waypoint [ ] outlier-partial [ ] outlier-full [ ] gitops-revert-conflict [ ] gitops-sync-window [ ] gitops-flux-slow [ ] authorship-ambiguity [ ]
- Additional checks (Section 13): exclusions configurable + auditable [ ] budget persists across restart [ ] every cause links a metric + span [ ] no-evidence change shown as unknown [ ] rephrased fault changes the analysis [ ] AI failure → manual review with inputs kept [ ] objective change recomputes [ ]
- Agentic checks: trajectory replay [ ] L2 hold → L3 execute [ ] edited plan executed with the edit recorded [ ] kill switch [ ]
- Architecture: one port swapped live by config during the demo [ ] ArchUnit [ ] 5 ADRs [ ] C4 [ ] all 10 patterns visible in code
- Deliverables: runnable app [ ] dedicated repo with commits made during the event [ ] README [ ] freeze hash recorded [ ] every member can explain their part [ ] Google form submitted [ ]

## 7. Demo scripts
- **CP1 (5 min):** pick scenario A → indicator 14.2%, 142×, both windows + the assumption → attribution: DestinationRule/ledger-service, two fields, commit, evidence opens → B: canary excluded, no page → D: amplification + counters → E: SEV-2, pod named → change the objective to 99% live → everything recomputes.
- **CP2 (5 min):** A full chain to verified closure with budget consumed → F refused (principal, 22 min) → G refused (controller named, flap predicted) → H escalates, no loop, UI readable → Q injection flagged → R five faults rejected by the named layers → same action held at L2, executed at L3 → kill switch.
- **Final (3 min story):** "02:05, payments failing; the engineer restarted the wrong service for 22 minutes. Our platform took 20 seconds and knew when NOT to act." Live: A end to end, then F / G refusal, then Q, then kill one API instance behind nginx. Close with the calibration numbers.

## 8. Risks and fallbacks
| Risk | Fallback |
|---|---|
| LLM quota / outage | `rules` adapter auto-fallback through the circuit breaker; demo the breaker itself |
| Docker stack too heavy (6–8 GB) | Run the stack only for the R7 / R13 demo; fixture adapters otherwise |
| Part II runs late | Phase 1–2 must be solid first; Part II features land only behind green tests |
| Merge conflicts | Separate worktrees per member; frontend only talks to the API contract |
| Venue Wi-Fi | Local model fallback (Ollama) and pre-pulled docker images |
