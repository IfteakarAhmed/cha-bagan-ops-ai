# ADR 0001: Hexagonal architecture with a pure `core/`

Status: accepted. Evidence is in the code paths named below.

## Context
The platform must run the same decision logic against fixture data today and live telemetry, a real cluster or a model tomorrow. Judges regenerate fixtures
and swap adapters, so a rule must never depend on how data arrives. The team works in parallel by package, so the boundary has to be mechanical, not a convention.

## Decision
Two Maven modules. `core/` is pure Java 21: domain rules and the ports. `app/` is Spring Boot 3: REST, JDBC, Flyway, adapters, the worker.

- Driven ports in `core`: `core/src/main/java/com/chabagan/ops/core/observe/` (`MetricsQuery`, `LogQuery`, `TraceQuery`, `ChangeEventSource`, `Clock`),
  `core/.../remediation/Remediation.java`, `core/.../agent/AiReasoner.java`. Driving port: `core/.../incident/IncidentCommand.java`.
- Adapters in `app`: `app/.../store/Fixture{Metrics,Log,Trace}Query.java`, `FixtureChangeEventSource.java`, `app/.../remediation/SimulatedClusterRemediation.java`,
  `app/.../agent/RulesReasoner.java` and `ReasonerSelector.java` (rules, llm, fault).
- Adapter choice is configuration: `ops.remediation.adapter` (read on every call), `reasoning.adapter` in `config/agent.yaml`.
- `app/src/test/java/com/chabagan/ops/app/ArchitectureTest.java` fails the build if a class in `com.chabagan.ops.core..` depends on `org.springframework..`, `java.sql..`,
  `javax.sql..`, `jakarta.persistence..`, `com.chabagan.ops.app..` or an `..adapter..` package.

## Consequences
- The rules (SLI, attribution, ladder, gate, verification) are unit-tested without a database (`core/src/test/`).
- A second adapter for a port is additive. Today only the Remediation port could take one, and none exists, so "swap an adapter live" is a design property, not a demonstrated one for telemetry.
- The architecture test is narrower than the rule in `CLAUDE.md`: it does not forbid HTTP clients, LLM SDKs, telemetry or Git libraries in `core`. `core` has none today, but the build would not catch one.
- `Notification` and `AuditStore` ports listed in `CLAUDE.md` were not created; the event log is reached through `app/.../store/EventLog.java`.
- No live Prometheus/Loki/Tempo adapters exist, so the ports have one implementation each.

## Alternatives considered
- **One Spring module with package discipline.** Faster to write, but nothing stops a rule from importing JDBC; the boundary would rely on review under time pressure.
- **Rules inside SQL or controllers.** Rejected: untestable without Postgres and tied to the transport.
- **A hexagon per bounded context (several `core` modules).** More isolation than a 24-hour build needs.
