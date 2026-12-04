# ADR 0005: Recovery is verified by re-measuring the indicator, and closure is a separate human act

Status: accepted. Measured path unit-tested; demo scenario A uses the labelled simulated path.

## Context
"The action ran" is not "the service recovered", and a closed incident that quietly relapsed is the worst outcome. A model saying "fixed" must not count.
The fixtures are five-minute captures, and some end at the moment of the change, so honest handling of "no data after the fix" is required.

## Decision
- `core/src/main/java/com/chabagan/ops/core/verify/Verifier.java` re-runs the same SLI engine as R1 (`core/.../slo/SliCalculator.java`, same exclusions) on the requests at or after the time the change took effect, and compares burn with `recovered_burn_below` (1.0×).
  Policy is data: `config/verification.yaml`.
- Fewer than `min_post_action_seconds` of data gives `INSUFFICIENT_DATA`; nothing is claimed and the incident stays VERIFYING (`verification_inconclusive`).
- **Measured data always wins.** Only when the dataset holds too little data after the change, and the changed field holds the intended value, a configured profile is used (`simulated.actions.roll_back.residual_error_rate: 0.0002`); the result carries `method: "simulated"` and the note says so.
- `cause_removed` and `symptom_resolved` are recorded separately. Not recovered → back to PLANNING and, once `escalate_after_failed_verifications` is reached, ESCALATED with an evidence bundle; a rung that did not recover is not proposed again (no loop).
- A caller's `recovered: true` never decides; a disagreement is stored as `caller_claim.agrees_with_measurement=false`. The worker verifies automatically after executing (`VERIFICATION_AUTO`, `app/.../incident/VerificationService.java`).
- `RESOLVED` is reachable only from VERIFYING with a verification record, by a role holding `close` (`config/roles.yaml`; `auto_agent` never has it). The budget consumed is computed from the stored indicator.

## Consequences
- On scenario A the verification is **simulated**: the fixture has no requests after the change (`post_window.rows: 0`), so burn 0.2× comes from the config profile. This is labelled in the payload and the UI text, and must be stated to judges.
- Measured branch: `core/src/test/.../verify/VerifierTest.measuredDataWinsAndAPersistingSymptomIsNotARecovery`. No fixture reachable from the demo exercises it through the API; scenario H, which is meant to show a failed verification, is declined by attribution in this build.
- The threshold is a single burn number; there is no hold period or flapping detection after "recovered" (R12 is not built).
- A verification belongs to one attempt: leaving VERIFYING or reopening invalidates it.

## Alternatives considered
- **Trust the executor's success code.** Cheap, and exactly the failure mode the statement warns about.
- **Wait for live telemetry only.** Honest but impossible to demonstrate on replayed five-minute fixtures; hence the labelled simulation with a refusal when the cause is not actually removed.
- **Let the agent or the caller declare recovery.** Rejected: model output and callers cannot change the recovery state (`Guardrails`, the `caller_claim` field).
