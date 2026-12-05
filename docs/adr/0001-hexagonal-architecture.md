# ADR 0001: Hexagonal core with ArchUnit-enforced boundaries

Status: accepted.

## Context
The same decision logic must run on replayed fixtures today and on live telemetry, a real cluster or a language model tomorrow. Judges regenerate fixtures and swap adapters,
so a rule must never depend on how its data arrives. The team works in parallel by package, so the boundary has to be checked by the build, not by convention.

## Decision
Two Maven modules. `core/` is pure Java 21: domain rules and the ports. `app/` is Spring Boot 3: REST, JDBC, Flyway, adapters and the worker. One jar, two profiles (`api`, `worker`).

- **Driven ports** (interfaces in `core`): `core/.../observe/` (`MetricsQuery`, `LogQuery`, `TraceQuery`, `ChangeEventSource`, `Clock`), `core/.../remediation/Remediation.java`,
  `core/.../agent/AiReasoner.java`, `core/.../notify/Notification.java`, `core/.../audit/AuditStore.java`. **Driving port:** `core/.../incident/IncidentCommand.java`.
- **Adapters** (in `app`): `app/.../store/Fixture{Metrics,Log,Trace}Query.java`, `FixtureChangeEventSource.java`, `app/.../remediation/SimulatedClusterRemediation.java`, `app/.../remediation/git/GitRemediationAdapter.java`,
  `app/.../agent/{RulesReasoner,LlmReasoner}.java` (selected by `ReasonerSelector`; `fault` is the third reasoner mode in `config/agent.yaml`), `app/.../notify/RecordingNotification.java`, `app/.../store/EventLogAuditStore.java`.
- **Adapter choice is configuration:** `ops.remediation.adapter` (read on every call by `RemediationSelector`), `reasoning.adapter` in `config/agent.yaml`.
- **Enforcement:** `app/src/test/java/com/chabagan/ops/app/ArchitectureTest.java` (ArchUnit, one rule per test) fails the build if a class in `com.chabagan.ops.core..` depends on Spring, JDBC or a database library,
  an HTTP client or server, an LLM SDK, a Git library, a Kubernetes library, `com.chabagan.ops.app..` or an `..adapter..` package. It also checks that each port is an interface declared in `core`, that each has an adapter in `app`, and that notification adapters live in `app/.../notify`.

## Consequences
- Rules (SLI, attribution, ladder, gate, verification) are unit-tested without a database (`core/src/test/`).
- A second adapter for a port is additive. Today the telemetry ports have **only fixture adapters**; `Remediation` has two (simulated cluster; git sandbox with a simulated controller, the default, ADR 0004). "Swap an adapter at runtime" is a design property, demonstrated only by the reasoner selector and the remediation selector, not for live telemetry.
- The forbidden-package lists name well-known libraries; they are not a proof that no other dependency could slip in.
- The event log is reached through `app/.../store/EventLog.java`; `AuditStore` is a thin port over it.

## Alternatives
- **One Spring module with package discipline.** Faster to write, but nothing stops a rule from importing JDBC; the boundary would rest on review under time pressure.
- **Rules inside SQL or controllers.** Untestable without Postgres and tied to the transport.
- **One `core` module per bounded context.** More isolation than a 24-hour build needs.
