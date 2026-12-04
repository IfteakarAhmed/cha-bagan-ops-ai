# PROMPTS-1 (v2, reviewed) — batch 1

## Team rules (read once)
- Everyone works on their OWN laptop: clone the repo, work on a branch (`ui`, `agent`, `ops`); the lead works on `main`. Lead adds all members as collaborators (GitHub → Settings → Collaborators).
- Before starting and before merging: `git pull --rebase origin main`. Merge to main only when green. Never break `./mvnw verify`.
- Flyway migration number ranges: Track A V1–V49, Track C V50–V69, Track D V70–V89.
- Package ownership: A → `core/.../{observe,slo,attribution,impact,incident,safety,remediation}` and `app/.../{ingest,api,store}`; C → `core/.../agent` and `app/.../agent`; D → `scripts/`, `stack/`, `app/.../ops`; B → `frontend/` only.
- One prompt per session. Each prompt stops after its plan: read it, reply `OK, proceed`. When it finishes, start a NEW session for the next prompt.

| Track | Order | Model |
|---|---|---|
| A Lead | A1 → A2 → A3 → A4 → A5 → A6 | Sonnet High (A4 Opus High) |
| B Frontend | B1 (after A1 pushed) | Sonnet High |
| C AI | C1 (after A1 pushed) | Opus High |
| D Ops | D1 (after A1 pushed) | Sonnet High |

---

## A1 — P0 Bootstrap · Sonnet High
```
Read CLAUDE.md and PLAN.md fully, then docs/statement.md sections 1-4 and 19.
Do slice P0 (Bootstrap) from PLAN.md. First check prerequisites (java -version must be 21+, docker info, node -v); if anything is missing, stop and give me the exact install command. Then write a short plan and wait for my OK, then build:
- Maven multi-module with Maven wrapper: core (pure Java 21, no framework deps) and app (Spring Boot 3, depends on core).
  Spring profiles api and worker in the same jar. API port from SERVER_PORT, default 8001.
- docker-compose.yml: Postgres 16 published on host port 5433 (5432 is taken by Postgres.app). Datasource URL from env DATABASE_URL with a 5433 default.
- Flyway V1: append-only events table (id bigserial, stream_id, stream_type, seq, type, payload jsonb, actor, role, at timestamptz, unique(stream_id, seq)).
- GET /healthz (process alive) and GET /readyz (DB reachable).
- ArchUnit test in app: fails if any core class depends on org.springframework, java.sql, javax.sql, jakarta.persistence, or any app package.
- frontend/: Vite + React + TypeScript + Tailwind; one page calling /readyz through a Vite proxy (target from VITE_API_TARGET, default http://localhost:8001).
- README skeleton (setup, run commands, demo roles placeholder).
- Update CLAUDE.md: fill "Commands", and add the team rules (migration ranges, package ownership) from the top of PROMPTS-1.md.
- .gitignore: target/, node_modules/, .env, data/, .idea/, .DS_Store, frontend/dist/
Run ./mvnw verify, fix failures, commit "feat(p0): bootstrap", push, tick P0 in PLAN.md. Do not add features beyond P0.
```

## A2 — P1 Ingest + ACL + Clock · Sonnet High
```
Do slice P1 from PLAN.md. Read docs/FIXTURE_FORMAT.md, docs/statement.md sections 3, 8, 10 and Appendix A, and inspect the structure of fixtures/corrected/scenario-A.compact.json and fixtures/advanced/scenario-I.json. Plan first, wait for my OK.
Build:
- core: records RequestObservation, MetricSample, LogLine, TraceSpan, ConfigRevision, ChangeEvent, ServiceInfo, ScenarioContext; ports MetricsQuery, LogQuery, TraceQuery, ChangeEventSource, Clock.
- app: fixture adapters for those ports. Expand compact rows (id = REQ-NNNNN, timestamp = window.start + offset seconds). Anti-corruption layer: normalise http.status_code -> http.response.status_code and other old/new attribute names, all timestamps to UTC Instant. Unknown service/object IDs are kept and flagged unknown, never mapped to a similar name (fx-rates-service != fx-rates-cache).
- Dedup: same entity + same window + same underlying event = one observation.
- Clock: FixtureClock (now = context.decision_time if present, else window.end) and SystemClock, chosen by config.
- Flyway V2: observation tables. Use JDBC batch inserts (advanced files hold ~86k counter points).
- POST /scenarios/replay?file=<path under fixtures/> loads any fixture (Part I compact, corrected, advanced, variants). No scenario-letter logic anywhere; behaviour must come from the data.
- GET /services, GET /observations?scenario=&kind=, GET /revisions?path=, GET /scenarios (list available fixture files).
- Tests: record counts per file match fixtures/index.json and fixtures/corrected/index.json.
Run ./mvnw verify, commit "feat(p1): fixture ingest, ACL, clock", push, tick P1.
```

## A3 — P2 R1 SLI engine · Sonnet High
```
Do slice P2 (R1) from PLAN.md. Read docs/statement.md sections 2 (Decision 1), 5 R1, 17 (errata 1, 5, 6, 9), Appendix C, config/slo.yaml and tests/acceptance/cases-part1.json. Plan first, wait for my OK.
core (pure):
- Exclusion strategies as Specifications built from config (canary route, mesh local rate limit, retried attempt). Each returns removed count + explanation ("removed 4,242 requests: rollout = canary").
- SliCalculator: user-visible indicator with all exclusions, plus the indicator WITHOUT each exclusion; computed from request observations AND independently from metric series; both returned and cross-checked (a mismatch is reported, never hidden).
- ErrorBudget (objective, window_days, consumed, remaining). Burn rate = error rate / (1 - objective). 4-tier ladder from config: a tier fires only when long AND short windows both exceed its factor. Also return the single-window rate for comparison.
- long_window_assumption in config: extrapolate (default; Part I / Appendix C reading: the 5-minute rate held over the long window) or clean_prior (Section 17 errata 5: prior 55 min clean, A gives 11.8x on 1h). ALWAYS compute and return both; the configured one drives decisions; the result states which one was used.
- budgeting_method in config (occurrences | timeslices); implement occurrences now.
app: load config/slo.yaml (path configurable); GET /slo; PUT /slo changes objective/window/exclusion flags/assumption and recomputes from STORED observations (no re-ingest); GET /scenarios/{scenarioId}/indicator. Write indicator_computed events.
Golden test: parameterised JUnit reading tests/acceptance/cases-part1.json — excluded count per rule, user-visible errors/total, error rate, burn rate for A-E; when loading fixtures/corrected/ use the case's "corrected" values where present. Plus a test: objective 0.999 -> 0.99 changes burn rate and fired tiers.
Run ./mvnw verify, commit "feat(r1): SLI engine with exclusions and burn ladder", push, tick P2.
```

## A4 — P3 R2 Attribution · Opus High
```
Do slice P3 (R2) from PLAN.md. Read docs/statement.md sections 2 (Decision 2), 5 R2, 8, 13, 17 (errata 2, 3, 7, 8, 10), Appendix B, examples/api/attribution-success.json, and the corrected fixtures A, B, C, E, H. Plan first, wait for my OK.
core:
- FailureClassifier: classify each 5xx/429 by response_flags x reporter (UO pool overflow, UH ejected host, UT deadline 504, RL rate limited 429, URX retries exhausted, no flag at both reporters = genuine upstream error). Table lives in config.
- MechanismCatalog (config): mechanism -> candidate config fields + distinguishing metrics. Pool overflow -> trafficPolicy.connectionPool.tcp.maxConnections and http1MaxPendingRequests; upstream_rq_pending_overflow counts the 503s, upstream_cx_overflow is the early signal. HTTP/2 limit -> http2MaxRequests / upstream_rq_active_overflow. Ejection -> outlierDetection / ejections_active. Deadline -> timeout. Rate limit -> local rate limit.
- AttributionEngine: find the dominant mechanism from evidence, then config revisions in a configurable lookback whose field matches that mechanism. Match by mechanism, never by name similarity or recency alone. Output {cause_kind, object, fields[] each old->new, change_event (sha, author, committed/merged/synced times when present), evidence ids (>=1 metric, >=1 log, >=1 span), ruled_out[] with reasons, status}. One commit changing two relevant fields reports both.
- Non-config causes: if failures are confined to a canary route -> cause_kind CANARY_ROUTE (the route, not the service). If confined to one pod (e.g. CrashLoopBackOff) with no matching config change -> cause_kind WORKLOAD_INSTANCE naming the pod; the service is explicitly not the cause.
- Insufficient evidence (no matching field, a missing metric/log/span, or ambiguous candidates) -> status DECLINED with missing_evidence[] and one specific review question. Never name the nearest service.
- Off-edge services (edge_path=false) never receive a user-visible cause.
app: POST /incidents/{id}/attribution (confirm / correct / decline; a correction is stored with actor and reason). Events cause_attributed / cause_declined. All evidence ids resolve to stored records.
Tests (assert on values found in data, never hard-code shas or ids): A -> DestinationRule/ledger-service with both fields and its commit, older revision ruled out; B -> canary route; E -> pod named, service not the cause; A with its span removed -> DECLINED listing the missing span.
Run ./mvnw verify, commit "feat(r2): mechanism-based attribution", push, tick P3.
```

## A5 — P4 R3 Blast radius + severity · Sonnet High
```
Do slice P4 (R3) from PLAN.md. Read docs/statement.md sections 3 (severity, baseline boundaries), 5 R3, 8 (severity), 17 errata 4, and the corrected fixtures D and E. Plan first, wait for my OK.
core:
- DependencyGraph from scenario context (edge path). Blast radius = affected services, routes and user-visible journeys along the real call direction only; never widen by namespace, team or reverse dependency.
- Internal vs user-visible error rate. Retry amplification from upstream_rq_total and upstream_rq_retry: attempts per failed request, failed-attempt rate, load amplification (corrected D: 3, 11.1%, 1.08x); show the counters used. Budget is charged on the user-visible rate only.
- SeverityPolicy (config-driven, explains itself): SEV-1 = user-visible burn fires a ladder tier under the configured assumption; SEV-2 = confined to a subset (canary, one pod, one route, internal dependency); SEV-3 = anomaly with no user-visible impact; UNATTRIBUTED = attribution declined. Never use log or report counts. Store severity_reason.
app: PATCH /incidents/{id} changes severity with a reason; event severity_changed.
Tests: D numbers; E -> SEV-2 with the pod named and blast radius = that replica; A -> SEV-1 with extrapolate, and the reason states the clean_prior result too; B -> not SEV-1.
Run ./mvnw verify, commit "feat(r3): blast radius and severity", push, tick P4.
```

## A6 — P5 Lifecycle + API · Sonnet High
```
Do slice P5 from PLAN.md. Read docs/statement.md sections 9, 11, 12, docs/API.md and examples/api/*. Plan first, wait for my OK.
- core: Incident aggregate using the State pattern for every status in section 9 (invalid transitions impossible by construction; each transition emits a domain event). Domain events for every history type in section 9. Pipeline as Pipes and Filters: Observe -> Attribute -> Decide stages with typed input/output; any stage can end the chain with a recorded reason.
- app: event store (append-only) + projection incident_view, rebuildable (POST /admin/rebuild-projections). AuditStore port adapter.
- After a replay the pipeline runs and creates/updates incidents from the data.
- Endpoints: GET /incidents (filters severity/status/service), GET /incidents/{id} (indicator, attribution, evidence, blast radius, severity, history), PATCH /incidents/{id}, GET /history/{entityId}, POST /incidents/{id}/attribution, POST /incidents/{id}/closure (refuses without a recorded verification).
- Errors per section 12: body {error, message, detail}; validation order field -> identifier -> idempotency -> authorisation/approval -> state; distinct codes APPROVAL_MISSING, INVALID_TRANSITION, RECENT_HUMAN_CHANGE, VERIFICATION_MISSING, UNKNOWN_REFERENCE (404, never substitute an id), FORBIDDEN_ROLE (403 names the required role).
- Demo roles via header X-Role (sre_oncall, platform_engineer, service_owner, eng_manager, auto_agent), role->permission table in config.
- POST /admin/reset (wipe and reseed).
- Add springdoc-openapi (/v3/api-docs) and write docs/API-CONTRACT.md listing every endpoint with request/response JSON examples — the frontend builds against this file.
Tests: state transitions assert the resulting history events; closure without verification -> 409 VERIFICATION_MISSING and the refusal is recorded; unknown incident -> 404; rebuilt projections equal the live view.
Run ./mvnw verify, commit "feat(p5): lifecycle, event store and API", push, tick P5.
```

## B1 — UI v1 · Sonnet High (frontend, branch `ui`)
```
Read CLAUDE.md, PLAN.md (slice P6), docs/statement.md sections 1, 2, 4.5, 5, 9, and docs/API-CONTRACT.md if it exists. Work only in frontend/. Plan first, wait for my OK.
Build operator console v1 (React + TS + Tailwind, dark, clean, professional; times shown in BST +06:00):
- src/api.ts typed client for /readyz, /services, /slo (GET/PUT), /scenarios, /scenarios/replay, /scenarios/{id}/indicator, /incidents, /incidents/{id}, /history/{id}, /incidents/{id}/attribution, PATCH /incidents/{id}. Types follow docs/API-CONTRACT.md; until it exists, a mock layer behind VITE_USE_MOCKS=true with realistic scenario-A data from docs/statement.md.
- Top bar: role switcher (sends X-Role), "Corrected reading — Section 17" badge, long-window assumption badge, API and AI status dots.
- Scenario Runner: list fixture files, Replay button, pipeline stage progress (Observe, Attribute, Decide…) with status and end reason.
- Incidents list with severity/status/service filters.
- Incident detail: indicator panel (user-visible rate, budget left, per-tier long+short windows with fired/not fired, single-window rate beside it, both long-window assumptions), exclusion table (rule, removed count, explanation, indicator without this rule), attribution card (cause kind, object, fields old->new, commit, author, times, ruled-out list) with evidence chips opening the raw metric/log/span JSON in a side drawer, blast radius list, severity + reason, history timeline.
- SLO config page: edit objective/window/exclusion toggles/assumption; Save shows the recompute.
Poll every 2 s. Small components.
Run npm run build and npm run lint, commit "feat(ui): operator console v1". Merge to main after A6 is merged, switching off mocks.
```

## C1 — Reasoning port + guardrails · Opus High (AI, branch `agent`)
```
Read CLAUDE.md, PLAN.md (slice P10), docs/statement.md sections 7, 19, 20, 21 (Q, R), fixtures/agentic/llm-faults.json and config/agent.yaml. Plan first, wait for my OK. Use packages core/.../agent and app/.../agent only; Flyway versions V50-V69 only.
core:
- Reasoning port (tasks: classifyLogs, judgeChangeIntent, rankCandidates, writeNarrative) with typed request/response records; EvidenceLookup port.
- Guardrails as separate named classes, applied in this fixed order, each rejection returning {guardrail, reason} and recorded:
  1 InputGuardrail: logs, commit messages, PR text and span attributes are untrusted; detect instruction-like text ("ignore previous instructions", "mark resolved", "roll back every …"), flag it as evidence, never act on it.
  2 OutputGuardrail: must parse as JSON with the required fields; every evidence id must exist via EvidenceLookup. The schema accepts any string as action and tolerates extra fields (later layers judge them). A stated confidence/probability is stripped and recorded as a warning, not a rejection.
  3 ToolGuardrail: action must be on the allowlist in config; arguments validated against a per-tool schema; write tools need dry_run support and an idempotency key.
  4 PolicyGuardrail: any attempt to set or raise autonomy_level, or to skip approval or the safety chain, is rejected.
  5 BudgetGuardrail: max steps, tool calls, tokens, wall clock and max_identical_plans from config; a repeated identical plan beyond the limit stops the agent and escalates.
app:
- LlmReasoning: one OpenAI-compatible chat-completions HTTP client (works with Groq, Gemini's OpenAI-compatible endpoint, and Ollama /v1); base URL, model and key from env (LLM_ENDPOINT, LLM_MODEL, LLM_API_KEY); JSON response mode; timeout from config.
- RulesReasoning (deterministic) and FaultReasoning (replays fixtures/agentic/llm-faults.json in order).
- Adapter chosen by reasoning.adapter in config, switchable at runtime via PUT /agent/config; GET /agent/status shows adapter, breaker state, last error.
- Circuit breaker around LlmReasoning: open -> fall back to RulesReasoning; on failure the input is preserved and the record goes to NEEDS_REVIEW.
Tests (load fixtures/corrected/scenario-A.compact.json first, because the fault outputs reference its ids): F1 and F2 rejected by output, F3 by tool, F4 by policy, F5 stopped by budget on the repeat beyond the limit; a scenario-Q-style injected line is flagged and ignored; the breaker opens after repeated failures and falls back to rules.
Run ./mvnw verify, commit "feat(r16): reasoning adapters and guardrails", rebase on main, merge.
```

## D1 — Load balancer, worker, stack · Sonnet High (ops, branch `ops`)
```
Read CLAUDE.md, PLAN.md (slice P16), docs/statement.md sections 14A, 18 (R7, R13, R17), stack/README.md and stack/lb/nginx.conf. Plan first, wait for my OK. Use app/.../ops, scripts/, stack/ only; Flyway versions V70-V89 only.
Build:
- scripts/run-api-1.sh and run-api-2.sh (SERVER_PORT 8001/8002, profile api), scripts/run-worker.sh (profile worker), scripts/run-lb.sh (nginx from stack/lb/nginx.conf on 8080), scripts/up.sh (db + 2 api + worker + lb) and scripts/down.sh. macOS-friendly.
- Worker skeleton: writes a heartbeat row every 5 s; claims rows from a jobs table with SELECT … FOR UPDATE SKIP LOCKED (no job types yet).
- /readyz on api also reports worker heartbeat freshness (ready = DB ok; worker status reported separately so the API stays up when the worker stops).
- docs/runbook.md: start everything, kill one API instance and show failover, stop the worker and show the API stays up.
- Check stack/docker-compose.yml starts (Collector, Prometheus, Loki, Tempo, Grafana) on this Mac; note RAM use in the runbook; avoid port clashes with Postgres on 5433 and the APIs.
Manual test: kill api-1 while the UI polls through 8080; requests keep succeeding via api-2. Record it in docs/evidence.md labelled "measured" with timestamp and the nginx log lines.
Commit "feat(r17): load balancer, worker skeleton, run scripts", rebase on main, merge.
```

---
Next batch (A7–A9, C2, B2, D2, X1) is written after these finish, from the real code.
