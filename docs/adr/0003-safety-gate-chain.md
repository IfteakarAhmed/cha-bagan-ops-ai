# ADR 0003: The safety gate is a configured chain of guards

Status: accepted.

## Context
The costliest failure for an incident commander is a confident wrong action: undoing a human's emergency fix, fighting a GitOps controller that will revert it, or widening an outage.
"Know when not to act" must be code that no prompt, model reply or caller can bypass, and each refusal must say which rule fired.

## Decision
- Chain of Responsibility in `core/src/main/java/com/chabagan/ops/core/safety/SafetyChain.java`; one class per guard in `core/.../safety/guard/`: `HumanRecencyGuard`, `EmergencyGuard`, `SelfHealOwnerGuard`, `SyncWindowGuard`, `IdempotencyGuard`, `BlastRadiusGuard`, `AutonomyLevelGuard`, `ApprovalGuard`.
- Order and thresholds are data: `config/safety.yaml` (`chain`, 30-minute human window, blast-radius limit); autonomy per action in `config/agent.yaml`. A guard class missing from `chain`, or a name with no class, stops startup (`SafetyChain.of`).
- Each guard returns PASS, HOLD or REFUSE. REFUSE ends the chain (plan becomes `refused_and_escalated`); HOLDs accumulate (plan becomes `held_for_approval` with every reason).
  A named human approval covers a HOLD, never a REFUSE (`docs/API-CONTRACT.md` §4.4).
- The gate runs three times: at planning (`app/.../incident/PlanService.java`), when an action is requested (`ExecutionGate.java`), and in the worker just before applying (`app/.../worker/ActionExecutor.java`). `app/.../safety/GateService.java` assembles the evidence.
- The agent goes through the same gate: it requests an action only at L3 and only if the gate allows (`app/.../agent/AgentService.java`); `core/.../agent/Guardrails.java` rejects any model output that touches autonomy or approval.
- Observed: F is held (a person changed the object 22 min earlier; emergency commit); G is refused and escalated (Argo CD self-heal would undo the change, with a predicted flap).

## Consequences
- Adding a guard is a class plus a name in YAML. Each guard has a unit test (`core/src/test/.../safety/GuardsTest.java`, `SafetyChainTest.java`) and the scenarios have golden tests (`GateGoldenTest`, `GateSyncWindowTest`).
- A guard only changes an action whose target equals the cause's object; it never matches the nearest name.
- Conservative by default: scenario A's `roll_back` is held because the radius is SERVICE_WIDE (limit CANARY_SUBSET) and `roll_back` needs L2 while incidents start at L1. Operators must approve even a correct fix.
- The "controller" and "human principal" facts come from the fixture's `context` (`controllers`, `human_principals`); with live data that wiring does not exist yet.
- Behind the gate sit two adapters (ADR 0004): the simulated cluster and the git adapter (default) (revert PR, CI, merge, simulated controller sync, compensation). The controller and human facts still come from the fixture `context`, not a live feed.

## Alternatives
- **One policy function with if/else.** Fine for three rules, unreadable and unexplainable for eight; no per-guard reason or test.
- **Ask the model whether an action is safe.** Rejected: not deterministic and can be talked out of it (prompt injection); guardrails are code.
- **Approval-only (everything needs a human).** Safe, but then the platform proposes and never acts, and cannot tell a routine retry from a risky rollback.
