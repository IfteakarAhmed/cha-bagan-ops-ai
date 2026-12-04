# CHA-BAGAN OPS AI

Agentic AI incident commander for a service mesh — team **Cosmic Quartet**, AI Builders Hackathon 2026 finale.
Pipeline: Collect → Observe → Correlate → Attribute → Decide → Remediate → Verify → Learn.

> Status: P0 bootstrap. Plan and progress: [`PLAN.md`](PLAN.md). Spec: [`docs/statement.md`](docs/statement.md).
> Reading used: the **corrected** fixtures (`fixtures/corrected/`, statement Section 17). This README will say so in the UI too.

## Prerequisites
- **JDK 21** (the build targets Java 21), Docker, Node 20+ (for the frontend).
- No Maven install needed: use the wrapper `./mvnw`.

### JAVA_HOME (important)
Your default `java` may be newer than 21 (for example 25). Point Maven at JDK 21 in every shell you build from:

```bash
# macOS
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
# Linux (example path)
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk
```

Check with `./mvnw -v`: it must print `Java version: 21.x`.

## Setup
```bash
cp .env.example .env          # then edit placeholders; .env is never committed
docker compose up -d db       # Postgres 16 on host port 5433 (5432 is often Postgres.app)
```
Spring reads configuration from environment variables with local defaults (`DB_HOST`, `DB_PORT=5433`, `DB_NAME`, `DB_USER`, `DB_PASSWORD`, `SERVER_PORT=8001`).
To use your `.env` in a shell: `set -a; source .env; set +a`.

## Run
```bash
./mvnw verify                                   # build + tests (ArchUnit boundary test, Flyway/event-store tests); needs the DB up
java -jar app/target/app-0.1.0-SNAPSHOT.jar --spring.profiles.active=api      # API on :8001 (default profile)
java -jar app/target/app-0.1.0-SNAPSHOT.jar --spring.profiles.active=worker   # worker on :8003 (health endpoints only for now)
cd frontend && npm install && npm run dev       # UI on http://localhost:5173, proxies /readyz to :8001
```
- `GET /healthz` — process is up. `GET /readyz` — 200 when the database answers, 503 `{error,message,detail}` when it does not.
- Flyway migrates the database on start (`V1__events.sql`: append-only `events` table; UPDATE/DELETE are rejected, TRUNCATE is allowed for `/admin/reset`).

## Layout
| Path | What |
|---|---|
| `core/` | Pure Java domain (no Spring/JDBC/HTTP/LLM/telemetry/Git/k8s). Ports and domain logic. |
| `app/` | Spring Boot: adapters, REST, persistence, worker. Profiles `api` and `worker`, same jar. |
| `frontend/` | React + Vite + TypeScript + Tailwind operator console. |
| `config/` | `slo.yaml`, `agent.yaml` — thresholds, exclusions, ladder, safety rules. |
| `fixtures/`, `tests/acceptance/` | Scenario telemetry and golden expectations. |
| `stack/` | Part II telemetry stack (OTel Collector, Prometheus, Loki, Tempo, Grafana, nginx LB). |

The ArchUnit test (`app/src/test/.../ArchitectureTest.java`) fails the build if any class in `core` depends on Spring, `java.sql`, `javax.sql`, `jakarta.persistence`, or an app/adapter package.

## Ingest and replay (P1)
`POST /scenarios/replay?file=<path under fixtures/>` loads any fixture (Part I compact, `corrected/`, `advanced/`, variants) into Postgres and returns a short stable `dataset_id` (slug of the path: `corrected/scenario-A.compact.json` becomes `corrected-scenario-A`). Behaviour comes from the data, never from a scenario letter.
- Same file content + same directory: `unchanged`. Changed content or directory: the dataset is replaced in one transaction. Duplicates (same entity + window + event) are dropped and counted; nothing else is merged.
- Anti-corruption layer: ids derived (`REQ-00001`), offsets and OTLP nanos to UTC `Instant`, `http.status_code` to `http.response.status_code`, `Service_Name` to `service.name`. Unknown services and objects are kept verbatim and flagged (`unknown_service:<id>`, `unknown_object:...`), never mapped to a similar name. A timestamp without an offset is flagged `timestamp_ambiguous`.
- `scenario=` on every endpoint accepts a `dataset_id`, a path, or a label that matches exactly one loaded dataset (several: `400 ambiguous_scenario`).
- Endpoints: `GET /scenarios`, `GET /services`, `GET /observations?scenario=&kind=request|metric|log|span|revision|change`, `GET /revisions?path=`.
- Config: `FIXTURES_DIR`, `DIRECTORY_PATH` (`config/directory.yaml`, re-read on change, no restart), `CLOCK_MODE` (`fixture` | `system`). The fixture clock returns `context.decision_time`, else `window.end`, of the last replayed fixture.

## Demo roles
_Placeholder — seeded roles arrive with the lifecycle/API slice (P5) and the UI (P6):_ SRE on call, Platform engineer, Service owner, Engineering manager, plus the actor `auto-agent`.

## Reset / seed
_Placeholder — `POST /admin/reset` arrives in P5._

## AI approach, external dependencies, attribution, known limitations
_Placeholders — filled in P10–P18._

**Known limitation (R3):** severity is not recomputed after a human correction of the attribution or after `PUT /slo`; it is
computed when the attribution is recorded, and recomputed on demand as `computed_severity`. See [docs/IMPACT.md](docs/IMPACT.md).
