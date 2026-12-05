# ADR 0004: Remediation avoids fighting GitOps

Status: accepted and implemented (slice B5, `docs/GIT-REMEDIATION.md`). Two adapters sit behind the `Remediation` port. **The default in `application.yml` is `git` (`REMEDIATION_ADAPTER`, demo default; the test suite pins `simulated`); `REMEDIATION_ADAPTER=simulated` selects the simulated cluster.**

## Context
In a GitOps mesh the repository is the source of truth and a controller (Argo CD, Flux) reconciles the cluster to it. A direct edit of a live object is reverted by self-heal within seconds
(scenario G: revert within 30 s, a predicted flap while the bad value stays in Git). A platform that patches the cluster anyway starts a fight with the controller, hides the real change from reviewers
and may undo a person's emergency fix.

## Decision
- **Change goes through the repository.** With the `git` adapter a fix to a configured object is a revert in Git, never a patch of a running cluster. `GitRemediationAdapter` (`app/.../remediation/git/`, settings in `config/gitops.yaml`):
  1. builds a sandbox repository `managed-config/<dataset>/` (a bare `origin.git` plus a `work/` clone, git-ignored) from the dataset's config revisions;
  2. creates branch `revert/<incident>-<short-hash>` and runs `git revert` of the causing change;
  3. records a pull request (`git_prs`, migration `V10`) with branch, commits, diff, CI, merge status and sync;
  4. runs CI, `scripts/managed-config-ci.py`: required keys (schema), numeric bounds per field, and secret patterns on field names and values;
  5. merges (`no_ff`, so the pull request stays visible in history);
  6. asks the **simulated** GitOps controller to sync: it moves `deployed/pointer.json` to the merged commit, and times out if `deployed/.paused` exists.
- **Saga with compensation.** Events: `pr_opened`, `ci_passed` or `ci_failed`, `pr_merged`, `sync_applied`. Any failure after the branch exists compensates in reverse (revert the merge if it landed, close the PR, delete the branch, restore the working copy),
  records `remediation_compensated`, and the worker moves the incident to ESCALATED with the failure kind (`ci_failed`, `merge_conflict`, `sync_timeout`, `config_conflict`, ...). If the controller's deployed state differs from the trunk, `config_conflict` is recorded and nothing is touched.
- **Conflicts escalate, they are not overridden.** `SelfHealOwnerGuard` REFUSES a direct fix on an object a self-healing controller owns (unless its syncs are blocked by an open deny window; `SyncWindowGuard` holds an action outside a sync window). Evidence comes from `config/safety.yaml` (`gitops.evidence`).
  A REFUSE ends the chain (`refused_and_escalated`); an approval can lift a HOLD, never a REFUSE. `HumanRecencyGuard` and `EmergencyGuard` hold a revert of a change a person made within 30 minutes or a declared emergency.
- **Adapter choice is configuration.** `ops.remediation.adapter` (`application.yml`: `${REMEDIATION_ADAPTER:git}`) is read on every call by `RemediationSelector`. An unknown name is an error that lists the available adapters.
- **Idempotent and resumable.** The PR record is saved after each step and keyed by the idempotency key; a re-run resumes or returns the first PR and never opens a second one.
- Observed: G is refused and escalated by `self_heal_owner`; F is held. Sweep A-H: 145 passed, 0 failed in `simulated` mode and in `git` mode (2026-12-05).

## What stays simulated, and limits
- **The GitOps controller is simulated** (a pointer file). No Argo CD, Flux, Kubernetes or Istio is contacted, and the sandbox repository is local, not a Git host. The self-heal facts the guards use still come from the fixture `context`.
- **Cluster rungs stay on the simulated cluster.** Rungs that only write a marker (retry, refresh, circuit-break, quarantine, ...) are not repository changes: even with `adapter=git` they go to `SimulatedClusterRemediation` and are labelled `simulated`.
- **Fixture commit ids are not git hashes.** Each is stored as a `Fixture-Commit:` trailer and a tag `fx/<id>`; change events keep the fixture id and the adapter resolves it to the real commit. An unknown id is unknown, never a neighbour.
- **The saga is one outbox command**, with durable PR state so it can resume. It is not several outbox rows. The merge step re-checks the approval the safety chain required; the chain itself runs once before the adapter is called.
- `open_revert_pr` appears in `config/agent.yaml` (tool allowlist, level L1) but no code has that name. The pull request is opened by the git adapter when an approved `roll_back` runs. The agent's own act step records `apply_simulated_action`.
- Verification is unchanged: `measured` where the fixture has post-change data (H), else `simulated` (A).

## Alternatives
- **Patch the cluster directly and tell the controller to ignore it.** Fast, but disables the control the organisation relies on and leaves Git wrong.
- **Pause or disable self-heal, fix, re-enable.** Needs more privilege than an incident commander should hold and can leave self-heal off.
- **Never act, only report.** Safe, but the platform could not demonstrate the rungs that are safe to run.
- **Saga as separate outbox rows.** Cleaner replay boundaries, more machinery; durable PR state gives resume inside one command.
