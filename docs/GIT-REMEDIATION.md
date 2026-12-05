# Git remediation (slice B5)

Switch: `REMEDIATION_ADAPTER=git` (property `ops.remediation.adapter: git`; default `git` in `application.yml`; tests pin `simulated`). Read on every call. All settings: `config/gitops.yaml`.

| Part | Label |
|---|---|
| Sandbox repository `managed-config/<dataset>/` (bare `origin.git` + `work/` clone, git-ignored), built from the dataset's config revisions | **implemented** (real git) |
| Branch `revert/<incident>-<short-hash>`, `git revert`, pull request record (table `git_prs`, V10), CI (`scripts/managed-config-ci.py`: schema, bounds, secrets), merge | **implemented** |
| GitOps controller (moves `deployed/pointer.json`; `deployed/.paused` makes it time out) | **simulated** |
| Verification | **measured** where the fixture has post-change data, else **simulated** (unchanged) |

Fixture commit ids cannot be real git hashes. Each is carried as trailer `Fixture-Commit:` and tag `fx/<id>`; change events keep naming the fixture id and the adapter resolves it to the real commit. Unknown ids are unknown (never a neighbour).

Saga: pr_opened, ci_passed|ci_failed, pr_merged, sync_applied. Any failure after the branch exists compensates (revert the merge if it landed, close the PR, delete the branch, restore the working copy), emits `remediation_compensated`, and the worker sets the incident to ESCALATED. If the controller's deployed state differs from the trunk, `config_conflict` is recorded and nothing is touched. The PR record is saved after each step and keyed by the idempotency key, so a re-run resumes or returns the first PR. Cluster rungs (marker actions) stay on the simulated cluster.

API: `GET /incidents/{id}/remediation` (PRs: id, branch, commits, diff, CI, merge status, sync, failure, plus `labels`), and a `remediation` summary on `GET /incidents/{id}`.

## Status
Verified: `./mvnw verify` green (117 core + 238 app tests, ArchUnit and golden tests included; 20 adapter unit tests on temp git repos, 3 end-to-end tests through the worker). `scripts/git-remediation-demo.sh` (and `--fail-ci`) run end to end against the jar. `scripts/sweep.sh` A-H: 145 passed, 0 failed in `simulated` mode and in `git` mode.
Limits: the saga runs inside one outbox command (durable PR state allows resume), not as separate outbox rows. The merge gate re-checks the approval the safety chain required at merge time; the chain itself runs once before the adapter is called. Sweep scenario A in git mode reports verification `simulated: RECOVERED` (the fixture has no post-fix data), H `measured: NOT_RECOVERED`, as before.
