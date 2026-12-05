# ADR 0004: Remediation avoids fighting GitOps

Status: accepted as a design and a refusal rule. **The Git pull-request adapter is not built.** Only the simulated-cluster adapter exists.

## Context
In a GitOps mesh the repository is the source of truth and a controller (Argo CD, Flux) reconciles the cluster to it. A direct edit of a live object is reverted by self-heal within seconds
(scenario G: revert within 30 s, a predicted flap while the bad value stays in Git). A platform that patches the cluster anyway starts a fight with the controller, hides the real change from reviewers
and may undo a person's emergency fix.

## Decision
- **Change goes through the repository.** The intended path for a fix on a GitOps-owned object is a revert change in Git (a pull request), merged and synced by the controller, never a patch of the running cluster.
  The agent's tool allowlist names `open_revert_pr` (level L1: it may propose, a person acts) and `apply_simulated_action` (`config/agent.yaml`, `tools.write`). The ladder's last rung, `escalate`, is labelled `applies_via: git` in `config/ladder.yaml`.
- **Conflicts escalate, they are not overridden.** `SelfHealOwnerGuard` (`core/.../safety/guard/SelfHealOwnerGuard.java`) REFUSES a direct fix on an object a self-healing controller owns, unless that controller's syncs are blocked by an open deny window
  (`SyncWindowGuard` holds an action outside a sync window). Evidence of contention comes from `config/safety.yaml` (`gitops.evidence`: logs, `argocd_app_*` metrics). A REFUSE ends the chain; the plan becomes `refused_and_escalated`.
  An approval can lift a HOLD but never a REFUSE. `HumanRecencyGuard` and `EmergencyGuard` likewise hold a revert of a change a person made within 30 minutes or that is a declared emergency.
- **Two adapters behind one port.** `core/.../remediation/Remediation.java` (`apply`, `undo`, `snapshot`; idempotent on the command key; preconditions checked against the live value). `RemediationSelector` picks the adapter by `ops.remediation.adapter`, read on every call.
  Built: `SimulatedClusterRemediation` (rows in Postgres: `sim_objects`, `sim_changes`; results carry `"simulated": true`). Not built: a Git adapter. An unknown adapter name is an error that lists the available ones, never a silent fallback.
- Observed (`docs/RULES-OF-EVIDENCE.md`): G is refused and escalated by `self_heal_owner`; F is held.

## Consequences
- With the simulated adapter, "roll back" edits a Postgres row. Nothing talks to Git, Kubernetes, Istio or Argo CD. The GitOps rules are exercised only against facts in the fixture's `context` (`controllers`, `sync_windows`); there is no live controller lookup.
- `open_revert_pr` is allowlisted and has an autonomy level, but no code opens a pull request. A claim that the platform "opens revert PRs" would be false today.
- No saga compensation in reverse and no sync confirmation after a merge; the port has `undo`, which the simulated adapter implements.
- Choosing the PR path later is additive (a second `Remediation` bean, one config value); `core` may not import a Git library (ArchUnit, ADR 0001).

## Alternatives
- **Patch the cluster directly and tell the controller to ignore it.** Fast, but disables the control the organisation relies on and leaves Git wrong.
- **Pause or disable self-heal, fix, re-enable.** Needs more privilege than an incident commander should hold and can leave self-heal off.
- **Never act, only report.** Safe, but the platform could not demonstrate the rungs that are safe to run (retry with backoff, refresh, a single-route circuit break at L3).
