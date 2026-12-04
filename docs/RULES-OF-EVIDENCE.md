# Rules of Evidence

What each claim about this platform rests on. Status is exactly one of:

| Status | Meaning |
|---|---|
| **implemented** | The code exists and runs in this repository. It says nothing about whether the *data* it works on is real. |
| **simulated** | The effect or the number is produced by a stand-in (simulated cluster, labelled profile), not by a real system. |
| **measured** | The number is computed from stored observations (replayed fixture rows or series), not assumed. |
| **proposed** | Designed or planned, not built, or built but never run in the way the claim implies. |

Written from the code and from running scenarios A, F, G and H against the API. Paths are relative to the repository root.
I did not re-run `./mvnw verify` while writing this; test names are cited as evidence that a check exists, not that it currently passes.

## Inputs and environment

| Claim | Status | Where in code |
|---|---|---|
| Input data is the **organizers' fixtures replayed** into Postgres. It is not live traffic from a real mesh. | implemented | `app/src/main/java/com/chabagan/ops/app/ingest/ReplayService.java`, `fixtures/` |
| Fixtures pass an anti-corruption layer: ids derived, offsets to UTC, `http.status_code` aliased, unknown services/objects flagged and never mapped to a similar name. | implemented | `app/.../ingest/acl/` (`Timestamps`, `AttributeAliases`, `Dedup`), `app/.../ingest/directory/DirectoryService.java`, `config/directory.yaml`, `AclUnitTest` |
| We use the **corrected** reading of Part I (`fixtures/corrected/`), per statement Section 17. | implemented | `fixtures/corrected/`, `docs/statement.md` §17 |
| "Now" is the fixture's decision time, not the wall clock (Clock port, `CLOCK_MODE=fixture`). | implemented | `core/.../observe/Clock.java`, `app/.../ingest/FixtureClock.java`, `ClockConfig.java` |
| Telemetry is read through ports with **fixture adapters only**. No Prometheus, Loki, Tempo or OTel adapter exists. | implemented (fixture adapters) | `core/.../observe/{MetricsQuery,LogQuery,TraceQuery,ChangeEventSource}.java`, `app/.../store/Fixture*.java` |
| Live telemetry adapters and the `stack/` Collector pipeline feeding the app. | proposed | `stack/` is organizer-provided and not wired to `app/` |
| Replaying the same file twice does not double-count; duplicates (same entity, window, event) are dropped and counted. | implemented | `app/.../ingest/acl/Dedup.java`, `ReplayCountsTest` |

## Numbers

| Claim | Status | Where in code |
|---|---|---|
| Error rate, burn rate, budget and the four-tier ladder come from the stored request rows (and are cross-checked against the metric series). A: 4,260 of 30,000 failed, 14.2%, burn 142×. | measured | `core/.../slo/SliCalculator.java`, `RequestPath.java`, `MetricPath.java`, `CrossChecker.java`; `SliGoldenTest` against `tests/acceptance/cases-part1.json` |
| Exclusions (canary route, mesh local rate limit, retried attempt) are config-driven and each reports what it removed and the indicator without it. | measured | `config/slo.yaml`, `core/.../slo/Exclusion*.java` |
| The 5-minute fixture is extended to the 1 h / 6 h / 1 d / 3 d windows by an **assumption** (`extrapolate` default, `clean_prior` alternative). Both are returned; one drives the decision. The long-window burn is therefore an assumption, not a measurement. | simulated | `config/slo.yaml` (`long_window_assumption`), `core/.../slo/LongWindowAssumption.java`, `BurnLadder.java` |
| Changing the objective recomputes from stored data without re-ingest. | implemented | `app/.../slo/SloConfigService.java`, `PUT /slo`, `SliGoldenTest.changingTheObjectiveRecomputes…` |
| Retry amplification (attempts per failed request, load amplification) is computed from proxy counters when they exist, and says so when they do not. | measured | `config/impact.yaml`, `core/.../impact/RetryAmplification.java`, `ImpactGoldenTest` |
| The 72 h evaluator, scrape-gap handling, per-merchant SLI, OpenSLO/Prometheus export (R8). | proposed | not in `core/.../slo/` |

## Attribution and wording

| Claim | Status | Where in code |
|---|---|---|
| **Attribution is deterministic rules**: response flag × reporter → failure mode → mechanism → candidate config fields → the revision in the lookback window. No model is involved. | implemented | `config/attribution.yaml`, `core/.../attribution/{FailureClassifier,MechanismCatalog,AttributionEngine}.java` |
| A cause names object, field(s), old → new value, commit and cites metric, log and span ids, with ruled-out alternatives. When evidence is missing it declines (`NEEDS_REVIEW`) and lists what is missing. | implemented | `AttributionEngine.java`, `AttributionGoldenTest`, `AttributionReviewTest` |
| Attribution is correct on scenarios A, B (canary), C (mesh shedding), D (retries as amplifier), E (crashed pod). | implemented | `AttributionGoldenTest` (corrected fixtures). Not re-verified here for B–E; A, F, G observed by running them |
| Scenario H and scenario Q are **declined** by attribution in this build. H was observed (`NEEDS_REVIEW`, `cause_declined`). | implemented | `AttributionEngine.java`; `docs/API-CONTRACT.md` "C2" known limits |
| Causes from git/GitOps/k8s-audit/feature-flag change sources ranked by mechanism (R10), authorship ambiguity, advanced scenarios I–P. | proposed | no code; `fixtures/advanced/` is not exercised by the attribution tests |
| **Operator wording (summary, `what_i_did`, plan reason) is templates** filled from the decision, not generated prose. | implemented | `AttributionEngine.java` summary building, `config/ladder.yaml` (`chosen_because`), `app/.../agent/RulesReasoner.java`, `AgentService.java` |
| Severity (SEV-1/2/3) is derived from burn and blast radius, never from report counts; the reason is stored. | implemented | `config/impact.yaml`, `core/.../impact/SeverityPolicy.java`, `ImpactGoldenTest.severityFollowsMeasuredBurn…` |

## Reasoning, agent and guardrails

| Claim | Status | Where in code |
|---|---|---|
| **The default reasoner is `rules`. No language model answers in the default configuration.** `GET /agent/status` reports `is_language_model: false`. | implemented | `config/agent.yaml` (`reasoning.adapter: rules`), `app/.../agent/RulesReasoner.java`, `AgentApiTest.statusReportsTheAdapterReallyInUse…` |
| An `llm` adapter (OpenAI-compatible `chat/completions` over HTTP, key from `LLM_API_KEY`) exists in code. | implemented | `app/.../agent/ReasonerSelector.java` (`LlmReasoner`) |
| The `llm` adapter has **never been run against a live provider**. Only the no-key fallback to `rules` is tested. | proposed | `AgentAdapterTest` (fallback only) |
| An LLM improved, ranked or wrote any result shown in the demo. | proposed | nothing in the demo path calls a model |
| Five guardrail layers are code, not prompts: input (injection patterns flagged as evidence), output (schema, evidence ids must exist), tool (allowlist), policy (a reply cannot touch autonomy or approval), budget (steps, tool calls, tokens, identical plans). | implemented | `core/.../agent/Guardrails.java`, `config/agent.yaml`, `GuardrailsTest` |
| The five scenario-R faults are each rejected by a named layer and never used. | implemented | `app/.../agent/ReasonerSelector.java` (`FaultReasoner`), `fixtures/agentic/llm-faults.json`, `AgentFaultTest` |
| Injected instructions in logs/commit text are flagged and not followed. Proven on a **planted** attributed dataset; scenario Q itself cannot reach the agent. | implemented | `AgentApiTest.injectedInstructionsInObservedText…` |
| The agent acts only at autonomy L3 and only if the gate allows; default is L1, so it proposes and the plan is held. A kill switch drops to L0. | implemented | `app/.../agent/AgentService.java`, `AgentController.java`, `AgentApiTest` (L1 hold → L3 request, kill switch) |
| An LLM-down **circuit breaker**. What exists is a fallback to `rules` that is recorded (`adapter_fallback`); there is no breaker with open/half-open states. | implemented (fallback only) | `ReasonerSelector.Fallback` |
| Approval timeout, plan edit, mid-run take-over, wall-clock budget. | proposed | `docs/API-CONTRACT.md` "C2" known limits |

## Decision, safety and execution

| Claim | Status | Where in code |
|---|---|---|
| The recovery ladder (retry → refresh → circuit-break → fall back → roll back → quarantine → escalate) picks the first matching rung and records why the others were skipped. There is no restart rung. | implemented | `config/ladder.yaml`, `core/.../remediation/LadderPolicy.java`, `LadderPolicyTest` |
| Eight guards run in the configured order; each refusal names its guard. A REFUSE ends the chain, HOLDs accumulate. | implemented | `core/.../safety/SafetyChain.java`, `core/.../safety/guard/*`, `config/safety.yaml`, `SafetyChainTest`, `GuardsTest` |
| F: held (a human changed the object 22 min earlier; emergency commit). G: refused and escalated (Argo CD self-heal). Both observed. | implemented | `GateGoldenTest`, `app/.../safety/GateService.java` |
| The predicted flap for G is computed from the data where possible; the fixture's own 0.7%↔14% text is shown only as a labelled note; the low end is reported as not computable. | measured | `app/.../safety/FlapPredictor.java` |
| `POST …/actions` queues (event + outbox + idempotency key in one transaction); a **worker** applies. The same key twice gives one effect and an `action_replayed` event. | implemented | `app/.../incident/ActionService.java`, `app/.../worker/{OutboxWorker,ActionExecutor}.java`, `V8__outbox_and_idempotency.sql`, `ExecutionTest` |
| A killed worker loses nothing and applies nothing twice (lease expiry, idempotent apply). Tested with simulated workers inside one JVM. | implemented | `app/.../store/OutboxRepository.java`, `ExecutionTest.aWorkerKilledMidJob…`, `WorkerFaults.java` |
| **The fix itself is simulated.** `roll_back` edits rows in Postgres (`sim_objects`, `sim_changes`); no cluster, no Kubernetes, no Istio, no Git is touched. Results carry `"simulated": true`. | simulated | `app/.../remediation/SimulatedClusterRemediation.java`, `V9__simulated_cluster.sql` |
| Remediation through GitOps (revert PR, CI, sync confirmation, compensation in reverse). **GitOps is not implemented.** | proposed | `core/.../remediation/Remediation.java` names the port; no second adapter; `config/ladder.yaml` has `applies_via: git` only as a label |
| Fail closed: if the store cannot take the audit write, nothing is executed and reads are labelled `X-Ops-Mode: read-only-analysis`. | implemented | `app/.../store/StoreHealth.java`, `app/.../health/ReadOnlyModeFilter.java`, `ExecutionTest.whenTheStoreCannotTakeTheAuditRecord…` |
| A value changed after planning is never overwritten (precondition checked against the value the cluster holds now). | implemented | `ExecutionTest.aValueChangedAfterPlanning…`, `PreconditionFailedException.java` |

## Verification and closure

| Claim | Status | Where in code |
|---|---|---|
| Verification re-runs the same SLI engine on the data after the change and compares burn with a configured threshold (< 1×). Not enough data after the change gives `INSUFFICIENT_DATA`, never "recovered". | implemented | `core/.../verify/Verifier.java`, `config/verification.yaml`, `VerifierTest` |
| **When the dataset has post-change requests, the verification number is measured** (`method: "measured"`). | measured | `Verifier.verify` (measured branch), `VerifierTest.measuredDataWinsAnd…`. No fixture in the demo path exercises it end to end |
| **Scenario A's verification is a labelled simulated profile**: the fixture has no requests after the change (`post_window.rows: 0`), so the 0.0002 residual error rate (burn 0.2×) comes from `config/verification.yaml` and carries `method: "simulated"` in the payload and the note. | simulated | `config/verification.yaml` (`simulated`), `Verifier.java`, observed on `GET /incidents/INC-0001` |
| "Cause removed" and "symptom resolved" are recorded separately. | implemented | `VerificationResult.java` fields `cause_removed`, `symptom_resolved` |
| A failed verification returns to PLANNING and escalates with an evidence bundle (no loop); a rung that did not recover is not proposed again. | implemented | `VerificationService.java`, `config/verification.yaml` (`escalate_after_failed_verifications`), `VerificationTest`. Scenario H cannot demonstrate it (declined by attribution) |
| Closure only from VERIFYING, with a verification on record, by a human role; `budget_consumed_percent` is computed from the stored indicator. | implemented | `core/.../incident/IncidentState*.java`, `config/roles.yaml`, `IncidentLifecycleApiTest` |

## Records, architecture and operations

| Claim | Status | Where in code |
|---|---|---|
| Every decision is an append-only event; UPDATE and DELETE on `events` are rejected by a trigger; the incident row is a projection of the event fold. | implemented | `V1__events.sql`, `V6`, `V7`, `core/.../incident/IncidentProjection.java`, `app/.../store/IncidentProjector.java` |
| A command to rebuild every projection from the log. | proposed | none found |
| The 12 documented error situations use `{error, message, detail}` and the validation order in `docs/API-CONTRACT.md` §1; the three 409s have distinct codes. | implemented | `app/.../api/{ErrorCode,ApiExceptionHandler}.java`, `ErrorCatalogTest`, `ApiErrorsTest` |
| `core/` imports no Spring, JDBC or app/adapter classes (build-enforced). It is **not** enforced that core avoids HTTP clients or LLM SDKs; it simply has none. | implemented | `app/src/test/java/com/chabagan/ops/app/ArchitectureTest.java` |
| Ports named in `CLAUDE.md` `Notification` and `AuditStore`. | proposed | not present as ports; `events` is accessed through `app/.../store/EventLog.java`; the outbox `kind` allows `'notification'` but nothing consumes it |
| **One worker** in the demo; the API and worker run as separate processes of one jar. | implemented | `--spring.profiles.active=worker`, `app/src/main/resources/application-worker.yml` |
| **Multi-instance (R17)**: two API instances behind nginx, a kill mid-incident, replay applied once across instances. Not done. | proposed | `stack/lb/nginx.conf` is an unused template |
| An operator console drives the incident flow against the real API: scenario runner, guided and expert incident views, attribution with evidence and ruled-out alternatives, plan with ladder and safety-gate table, approve, run fix, verified before/after (with its `simulated` label), close, history, SLO config. Walked through in a browser against a live API and worker; no UI automated tests. | implemented | `frontend/src/api.ts`, `components/runner/ScenarioRunner.tsx`, `components/guided/`, `components/incidents/PlanPanel.tsx` |
| The console defaults to **mock mode** (`VITE_USE_MOCKS=true`); real-API results need `VITE_USE_MOCKS=false`. Mock data is badged. | simulated | `frontend/.env.development`, `frontend/src/mocks/transport.ts` |
| Dashboard worker, outbox-queue and action counters are mock data; the API has no endpoint for them. Per-service burn, error rate, budget and exclusions on the dashboard come from the API. | simulated | `frontend/src/components/dashboard/PlatformHealthStrip.tsx` (badge `mock`) |
| UI for the agent run, autonomy level, kill switch, action undo, plan editing, trajectory replay and the calibration page. The endpoints exist (except trajectory replay beyond `agent_step` events, plan editing and calibration); the screens do not. | proposed | no calls to `/agent/*` or `…/undo` in `frontend/src/api.ts` |
| Own telemetry and alerts (R7), calibration and learning from corrections (R14). | proposed | none |
