package com.chabagan.ops.app.remediation.git;

import com.chabagan.ops.core.observe.ChangeEventSource;
import com.chabagan.ops.core.observe.Clock;
import com.chabagan.ops.core.observe.ConfigRevision;
import com.chabagan.ops.core.remediation.ActionCommand;
import com.chabagan.ops.core.remediation.ChangePlanner;
import com.chabagan.ops.core.remediation.FieldEdit;
import com.chabagan.ops.core.remediation.ObjectState;
import com.chabagan.ops.core.remediation.PreconditionFailedException;
import com.chabagan.ops.core.remediation.Remediation;
import com.chabagan.ops.core.remediation.RemediationContext;
import com.chabagan.ops.core.remediation.RemediationEvent;
import com.chabagan.ops.core.remediation.RemediationFailedException;
import com.chabagan.ops.core.remediation.RemediationOutcome;
import com.chabagan.ops.core.remediation.RemediationOutcome.AppliedEdit;
import com.chabagan.ops.core.remediation.RemediationUnavailableException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * Remediation adapter 2 (config {@code ops.remediation.adapter: git}): the change goes through a REAL git repository the
 * way a GitOps team would do it, and never straight to the live configuration. For an approved plan it
 *
 * <ol>
 *   <li>creates the branch {@code revert/<incident>-<short hash>} and {@code git revert}s the blamed commit,</li>
 *   <li>checks that the revert gives the values the plan expects, commits, pushes and opens a pull request record
 *       (event {@code pr_opened}),</li>
 *   <li>runs the CI check on the branch ({@code ci_passed} / {@code ci_failed}),</li>
 *   <li>merges only if CI passed and the approval the safety chain required is on record ({@code pr_merged}),</li>
 *   <li>lets the simulated GitOps controller apply the merged commit ({@code sync_applied}); if the controller's desired
 *       state differs it records {@code config_conflict} instead and overwrites nothing.</li>
 * </ol>
 *
 * Any failure after the branch exists runs the compensation in reverse (revert the merge if it landed, close the pull
 * request, delete the branch, restore the working copy; event {@code remediation_compensated}) and ends in
 * {@link RemediationFailedException}, which the worker turns into an escalation. The pull request record is saved
 * after every step and keyed by the command's idempotency key, so a second run resumes or returns the first and never
 * opens a second pull request. Actions that only write a marker (the ladder's cluster rungs) are not repository changes:
 * they go to the simulated cluster and stay labelled simulated.
 *
 * Labels (docs/RULES-OF-EVIDENCE.md): the repository, the revert, the pull request, CI and the merge are
 * <b>implemented</b>; the GitOps controller (the pointer file) is <b>simulated</b>.
 */
@Component
public class GitRemediationAdapter implements Remediation {

    public static final String NAME = "git";

    private final GitOpsConfigSource config;
    private final ChangeEventSource changes;
    private final PullRequestStore prs;
    private final Remediation cluster;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final CiRunner ci = new CiRunner();
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    @Autowired
    public GitRemediationAdapter(GitOpsConfigSource config, ChangeEventSource changes, PullRequestStore prs,
            @Qualifier("simulatedClusterRemediation") Remediation cluster, Clock clock, ObjectMapper mapper) {
        this.config = config;
        this.changes = changes;
        this.prs = prs;
        this.cluster = cluster;
        this.clock = clock;
        this.mapper = mapper;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public RemediationOutcome apply(ActionCommand command) {
        return run(PullRequest.APPLY, command);
    }

    @Override
    public RemediationOutcome undo(ActionCommand command) {
        return run(PullRequest.UNDO, command);
    }

    /** What the cluster holds: the object as the DEPLOYED commit has it, plus the simulated cluster's marker fields. */
    @Override
    public ObjectState snapshot(String scope, String objectRef) {
        ObjectState simulated = cluster.snapshot(scope, objectRef);
        ReentrantLock lock = lock(scope);
        lock.lock();
        try {
            GitOpsConfig cfg = config.current();
            Sandbox sb = new Sandbox(cfg);
            sb.ensureSeeded(scope, revisions(scope));
            String deployed = sb.pointer(scope).commit();
            Optional<ConfigFile.Doc> doc = sb.readObject(scope, deployed, objectRef);
            if (doc.isEmpty()) {
                return simulated;
            }
            Map<String, String> fields = new LinkedHashMap<>(doc.get().fields());
            simulated.fields().forEach((k, v) -> {
                if (k.startsWith(ChangePlanner.MARKER_PREFIX)) {
                    fields.put(k, v);
                }
            });
            return new ObjectState(objectRef, sb.count(scope, deployed), fields);
        } catch (Git.Unavailable | Git.Failure | UncheckedIOException | IllegalStateException e) {
            return simulated;                     // the repository cannot be read: say what the simulated cluster knows
        } finally {
            lock.unlock();
        }
    }

    /** POST /admin/reset: removes the sandbox repositories (only folders this adapter created). */
    public int resetSandbox() {
        return Sandbox.resetAll(config.current());
    }

    // ------------------------------------------------------------------------------------------------ entry

    private RemediationOutcome run(String kind, ActionCommand c) {
        if (c.marker()) {                         // a cluster rung: not a repository change, simulated and labelled so
            return PullRequest.APPLY.equals(kind) ? cluster.apply(c) : cluster.undo(c);
        }
        RemediationContext ctx = c.context();
        if (ctx == null) {
            throw new PreconditionFailedException(c.objectRef(), "change", "a command naming the incident and the blamed change", null);
        }
        GitOpsConfig cfg = config.current();
        Sandbox sb = new Sandbox(cfg);
        ReentrantLock lock = lock(c.scope());
        lock.lock();
        try {
            try {
                sb.ensureSeeded(c.scope(), revisions(c.scope()));
            } catch (Git.Unavailable | Git.Failure | UncheckedIOException e) {
                throw new RemediationUnavailableException("the managed-config repository could not be prepared: " + e.getMessage(), e);
            }
            Optional<PullRequest> existing = prs.findByKey(c.scope(), c.idempotencyKey(), kind);
            if (existing.isPresent()) {
                return resume(sb, cfg, c, existing.get());
            }
            return start(sb, cfg, c, kind);
        } catch (Git.Unavailable e) {
            throw new RemediationUnavailableException(e.getMessage(), e);
        } finally {
            lock.unlock();
        }
    }

    private RemediationOutcome start(Sandbox sb, GitOpsConfig cfg, ActionCommand c, String kind) {
        String ds = c.scope();
        RemediationContext ctx = c.context();
        String target;
        String fixtureRef;
        if (PullRequest.APPLY.equals(kind)) {
            fixtureRef = ctx.changeRef();
            target = sb.resolveChange(ds, fixtureRef).orElseThrow(() -> new PreconditionFailedException(c.objectRef(), "change",
                    "a commit named '" + fixtureRef + "' in the managed repository", "no such commit"));
        } else {
            PullRequest original = prs.findSynced(ds, c.actionId(), PullRequest.APPLY).orElseThrow(() -> new PreconditionFailedException(
                    c.objectRef(), "pull_request", "a merged and synced pull request for action " + c.actionId(), null));
            target = original.revertCommit;
            fixtureRef = original.id;
        }

        // The controller's desired state must already be what Git says. If not, somebody changed it outside Git: record, escalate, touch nothing.
        String head = sb.trunkHead(ds);
        Sandbox.Pointer pointer = sb.pointer(ds);
        if (!sb.sameTree(ds, pointer.commit(), head)) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("deployed_commit", pointer.commit());
            p.put("trunk_head", head);
            p.put("note", "config conflict: the GitOps controller has " + GitOpsController.shortHash(pointer.commit()) + " deployed but the trunk is at "
                    + GitOpsController.shortHash(head) + " with different content; nothing was changed, a person decides which is right");
            Map<String, Object> pr = new LinkedHashMap<>(p);
            pr.put("pr_id", null);
            throw new RemediationFailedException("config_conflict", String.valueOf(p.get("note")),
                    List.of(new RemediationEvent("config_conflict", clock.now(), pr)), p);
        }
        ConfigFile.Doc doc = sb.readObject(ds, head, c.objectRef()).orElseThrow(() -> new PreconditionFailedException(c.objectRef(),
                "object", "a configuration file for " + c.objectRef() + " in the repository", null));
        for (FieldEdit e : c.edits()) {
            String current = doc.fields().get(e.field());
            if (!e.holds(current)) {
                throw new PreconditionFailedException(c.objectRef(), e.field(), e.describeExpectation(), current);
            }
        }

        PullRequest draft = new PullRequest();
        draft.datasetId = ds;
        draft.incidentId = ctx.incidentId();
        draft.idempotencyKey = c.idempotencyKey();
        draft.kind = kind;
        draft.actionId = c.actionId();
        draft.objectRef = c.objectRef();
        draft.targetCommit = target;
        draft.fixtureRef = fixtureRef;
        draft.baseBranch = cfg.trunk();
        draft.baseCommit = head;
        draft.branch = branchName(PullRequest.APPLY.equals(kind) ? cfg.branchTemplate() : cfg.undoBranchTemplate(), ctx, c, target);
        PullRequest pr = prs.create(draft);
        if (pr != draft) {
            return resume(sb, cfg, c, pr);        // another worker created it between our lookup and our insert
        }
        return drive(sb, cfg, c, pr);
    }

    private RemediationOutcome resume(Sandbox sb, GitOpsConfig cfg, ActionCommand c, PullRequest pr) {
        return switch (pr.status) {
            case PullRequest.SYNCED -> outcome(pr, true);
            case PullRequest.CLOSED -> throw failureOf(pr);
            default -> drive(sb, cfg, c, pr);      // BRANCHING, OPEN, CI_PASSED or MERGED: continue where it stopped
        };
    }

    // ------------------------------------------------------------------------------------------------ the saga

    /** A step failed in a way compensation answers. */
    private static final class StepFailure extends RuntimeException {
        private final String kind;
        private final Map<String, Object> detail;

        StepFailure(String kind, String message, Map<String, Object> detail) {
            super(message);
            this.kind = kind;
            this.detail = detail;
        }
    }

    private RemediationOutcome drive(Sandbox sb, GitOpsConfig cfg, ActionCommand c, PullRequest pr) {
        try {
            if (PullRequest.BRANCHING.equals(pr.status)) {
                openPullRequest(sb, cfg, c, pr);
            }
            if (PullRequest.OPEN.equals(pr.status)) {
                runCi(sb, cfg, c, pr);
            }
            if (PullRequest.CI_PASSED.equals(pr.status)) {
                merge(sb, cfg, c, pr);
            }
            if (PullRequest.MERGED.equals(pr.status)) {
                sync(sb, cfg, c, pr);
            }
        } catch (StepFailure f) {
            throw compensate(sb, cfg, c, pr, f.kind, f.getMessage(), f.detail);
        } catch (Git.Failure | Git.Unavailable | UncheckedIOException | IllegalStateException e) {
            throw compensate(sb, cfg, c, pr, "git_error", e.getMessage(), Map.of());
        }
        return outcome(pr, false);
    }

    /** Steps (a) and (b): branch, revert, verify the planned values, commit, push, record the pull request. */
    private void openPullRequest(Sandbox sb, GitOpsConfig cfg, ActionCommand c, PullRequest pr) {
        String ds = c.scope();
        RemediationContext ctx = c.context();
        Git w = sb.work(ds);
        Git.Identity bot = new Git.Identity(cfg.botName(), cfg.botEmail(), clock.now());
        w.run("fetch", "--quiet", "origin", "--prune");
        w.run("checkout", "--quiet", "-f", "-B", cfg.trunk(), "origin/" + cfg.trunk());
        w.run("clean", "-fdq");
        w.ok("branch", "-D", pr.branch);          // a branch left by a crashed earlier try of THIS pull request
        w.ok("push", "--quiet", "origin", "--delete", pr.branch);
        w.run("checkout", "--quiet", "-b", pr.branch);
        pr.baseCommit = w.line("rev-parse", "HEAD");

        boolean isMerge = w.run("rev-list", "--parents", "-n", "1", pr.targetCommit).strip().split("\\s+").length > 2;
        List<String> revert = new ArrayList<>(List.of("revert", "--no-commit"));
        if (isMerge) {
            revert.addAll(List.of("-m", "1"));
        }
        revert.add(pr.targetCommit);
        try {
            w.run(revert.toArray(String[]::new));
        } catch (Git.Failure f) {
            w.ok("revert", "--abort");
            w.ok("reset", "--hard", "HEAD");
            throw new StepFailure("revert_conflict", "git revert of " + GitOpsController.shortHash(pr.targetCommit) + " does not apply cleanly on "
                    + cfg.trunk() + " (a later change touched the same lines): " + firstLine(f.output()), Map.of());
        }
        if (w.ok("diff", "--cached", "--quiet")) {
            throw new StepFailure("empty_revert", "reverting " + GitOpsController.shortHash(pr.targetCommit) + " changes nothing: the change is already undone", Map.of());
        }
        ConfigFile.Doc after = sb.readObjectInWorkTree(ds, c.objectRef()).orElse(null);
        for (FieldEdit e : c.edits()) {
            String got = after == null ? null : after.fields().get(e.field());
            if (!Objects.equals(got, e.value())) {
                throw new StepFailure("revert_mismatch", "the revert of " + GitOpsController.shortHash(pr.targetCommit) + " leaves " + c.objectRef() + " "
                        + e.field() + " = " + show(got) + " but the plan expects " + show(e.value()), Map.of("field", e.field()));
            }
        }

        String subject = subjectOf(w, pr.targetCommit);
        pr.title = (PullRequest.APPLY.equals(pr.kind) ? "Revert \"" : "Undo \"") + subject + "\" [" + ctx.incidentId() + "]";
        pr.body = body(c, pr, subject, w);
        w.run(bot, "commit", "--quiet", "-m", pr.title, "-m", commitTrailer(c, pr));
        pr.revertCommit = w.line("rev-parse", "HEAD");
        w.run("push", "--quiet", "origin", pr.branch);
        String diff = w.run("diff", pr.baseCommit, pr.revertCommit);
        pr.diff = diff.length() > 60_000 ? diff.substring(0, 60_000) + "\n... (diff truncated)\n" : diff;
        String stat = w.run("diff", "--shortstat", pr.baseCommit, pr.revertCommit).strip();
        pr.status = PullRequest.OPEN;
        pr.openedAt = clock.now();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("branch", pr.branch);
        p.put("base_branch", pr.baseBranch);
        p.put("base_commit", pr.baseCommit);
        p.put("reverts_commit", pr.targetCommit);
        p.put("change_event_commit", pr.fixtureRef);
        p.put("revert_commit", pr.revertCommit);
        p.put("title", pr.title);
        p.put("diff_stat", stat);
        p.put("note", "pull request " + pr.id + " opened: " + pr.title + " (branch " + pr.branch + ", " + stat + ")");
        pr.event("pr_opened", pr.openedAt, p);
        prs.save(pr);
    }

    /** Step (d): the CI script on the branch. Failing CI fails the pull request. */
    private void runCi(Sandbox sb, GitOpsConfig cfg, ActionCommand c, PullRequest pr) {
        Git w = sb.work(c.scope());
        w.run("fetch", "--quiet", "origin");
        w.run("checkout", "--quiet", "-f", "-B", pr.branch, "origin/" + pr.branch);
        w.run("clean", "-fdq");
        CiRunner.Result r = ci.run(w.dir(), cfg.ci());
        pr.ci = new LinkedHashMap<>(r.detail());
        pr.ci.put("duration_ms", r.durationMs());
        Instant at = clock.now();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("passed", r.passed());
        p.put("checks", r.detail().get("checks"));
        p.put("violations", r.detail().getOrDefault("violations", List.of()));
        p.put("ci_error", r.detail().get("ci_error"));
        p.put("script", cfg.ci().script());
        p.put("duration_ms", r.durationMs());
        if (!r.passed()) {
            String why = r.detail().get("ci_error") != null ? String.valueOf(r.detail().get("ci_error")) : firstViolation(r.detail());
            p.put("note", "CI failed on " + pr.id + ": " + why);
            pr.event("ci_failed", at, p);
            prs.save(pr);
            throw new StepFailure("ci_failed", "CI failed on " + pr.id + ": " + why, Map.of("ci", pr.ci));
        }
        p.put("note", "CI passed on " + pr.id + " (" + r.detail().get("files_checked") + " file(s): schema, bounds, secrets)");
        pr.status = PullRequest.CI_PASSED;
        pr.event("ci_passed", at, p);
        prs.save(pr);
    }

    /** Step (e): merge, only because CI passed AND the approval the safety chain required is on record. */
    private void merge(Sandbox sb, GitOpsConfig cfg, ActionCommand c, PullRequest pr) {
        RemediationContext ctx = c.context();
        if (ctx.requiresApproval() && (ctx.approvedBy() == null || ctx.approvedBy().isBlank())) {
            throw new StepFailure("merge_not_allowed", "the safety chain requires a person's approval before " + pr.id
                    + " may merge and none is on record", Map.of());
        }
        String gate = ctx.requiresApproval() ? "approved by " + ctx.approvedBy()
                : "no approval required: the safety chain allows this action at the current autonomy level";
        Git w = sb.work(c.scope());
        Git.Identity bot = new Git.Identity(cfg.botName(), cfg.botEmail(), clock.now());
        w.run("fetch", "--quiet", "origin");
        w.run("checkout", "--quiet", "-f", cfg.trunk());
        w.run("reset", "--quiet", "--hard", "origin/" + cfg.trunk());
        String before = w.line("rev-parse", "HEAD");
        try {
            w.run(bot, "merge", "--no-ff", "--quiet", "-m", "Merge " + pr.id + ": " + pr.title, pr.branch);
        } catch (Git.Failure f) {
            w.ok("merge", "--abort");
            w.ok("reset", "--hard", "HEAD");
            throw new StepFailure("merge_conflict", pr.id + " does not merge into " + cfg.trunk() + ": " + firstLine(f.output()), Map.of());
        }
        try {
            w.run("push", "--quiet", "origin", cfg.trunk());
        } catch (Git.Failure f) {
            w.ok("reset", "--hard", "origin/" + cfg.trunk());
            throw new StepFailure("push_rejected", "the trunk did not accept the merge of " + pr.id + ": " + firstLine(f.output()), Map.of());
        }
        pr.mergeCommit = w.line("rev-parse", "HEAD");
        pr.mergedAt = clock.now();
        pr.status = PullRequest.MERGED;
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("merge_commit", pr.mergeCommit);
        p.put("trunk_before_merge", before);
        p.put("strategy", "no_ff");
        p.put("merge_gate", gate);
        p.put("approved_by", ctx.approvedBy());
        p.put("note", pr.id + " merged into " + cfg.trunk() + " as " + GitOpsController.shortHash(pr.mergeCommit) + " (CI passed; " + gate + ")");
        pr.event("pr_merged", pr.mergedAt, p);
        prs.save(pr);
    }

    /** Step (f): the simulated GitOps controller applies the merged commit. */
    private void sync(Sandbox sb, GitOpsConfig cfg, ActionCommand c, PullRequest pr) {
        String ds = c.scope();
        Git w = sb.work(ds);
        String base = w.line("rev-parse", pr.mergeCommit + "^1");
        GitOpsController.Sync r = new GitOpsController(clock).sync(sb, ds, base, pr.mergeCommit, pr.id, cfg.sync());
        switch (r.outcome()) {
            case GitOpsController.Sync.CONFLICT -> {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("deployed_commit", r.deployedBefore());
                p.put("expected_base", base);
                p.put("merge_commit", pr.mergeCommit);
                p.put("note", "config conflict on " + pr.id + ": " + r.message());
                pr.event("config_conflict", clock.now(), p);
                prs.save(pr);
                throw new StepFailure("config_conflict", r.message(), Map.of("deployed_commit", String.valueOf(r.deployedBefore())));
            }
            case GitOpsController.Sync.TIMEOUT -> throw new StepFailure("sync_timeout", r.message(), Map.of());
            default -> { }
        }
        pr.deployedBefore = r.deployedBefore();
        pr.deployedAfter = r.deployedAfter();
        pr.syncedAt = clock.now();
        pr.status = PullRequest.SYNCED;
        pr.changes.clear();
        pr.changes.addAll(diffOf(sb, ds, base, pr.mergeCommit, c.objectRef()));
        pr.versionBefore = sb.count(ds, base);
        pr.versionAfter = sb.count(ds, pr.mergeCommit);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("deployed_before", pr.deployedBefore);
        p.put("deployed_after", pr.deployedAfter);
        p.put("controller", "simulated GitOps controller (pointer file " + sb.pointerFile(ds).getFileName() + ")");
        p.put("note", "sync applied for " + pr.id + ": deployed " + GitOpsController.shortHash(pr.deployedBefore) + " -> " + GitOpsController.shortHash(pr.deployedAfter)
                + " (simulated controller)");
        pr.event("sync_applied", pr.syncedAt, p);
        w.ok("branch", "-D", pr.branch);          // housekeeping only: the pull request record keeps everything
        w.ok("push", "--quiet", "origin", "--delete", pr.branch);
        prs.save(pr);
    }

    // ------------------------------------------------------------------------------------------------ compensation

    /**
     * Reverse order of what was done: take the merge back out of the trunk if it landed, close the pull request, delete
     * the branch, restore the working copy. Each step is attempted whatever the others did and recorded with its result.
     */
    private RemediationFailedException compensate(Sandbox sb, GitOpsConfig cfg, ActionCommand c, PullRequest pr, String kind, String reason,
            Map<String, Object> detail) {
        String ds = c.scope();
        List<Map<String, Object>> steps = new ArrayList<>();
        boolean restored = true;
        Git w = sb.work(ds);
        Git.Identity bot = new Git.Identity(cfg.botName(), cfg.botEmail(), clock.now());
        String base = pr.baseCommit;
        if (pr.mergeCommit != null) {
            try {
                base = w.line("rev-parse", pr.mergeCommit + "^1");
                w.run("fetch", "--quiet", "origin");
                w.run("checkout", "--quiet", "-f", cfg.trunk());
                w.run("reset", "--quiet", "--hard", "origin/" + cfg.trunk());
                if (w.line("rev-parse", "HEAD").equals(pr.mergeCommit)) {
                    w.run("revert", "--no-commit", "-m", "1", pr.mergeCommit);
                    w.run(bot, "commit", "--quiet", "--allow-empty", "-m", "Compensate " + pr.id + ": revert the merge", "-m",
                            "The remediation failed after the merge (" + kind + "); the trunk is put back to its content before the merge.");
                    w.run("push", "--quiet", "origin", cfg.trunk());
                    steps.add(step("revert_merge", "ok", "reverted the merge " + GitOpsController.shortHash(pr.mergeCommit) + " on " + cfg.trunk()
                            + " as " + GitOpsController.shortHash(w.line("rev-parse", "HEAD"))));
                } else {
                    restored = false;
                    steps.add(step("revert_merge", "skipped", "the trunk moved after the merge; other people's commits are not touched"));
                }
            } catch (RuntimeException e) {
                restored = false;
                w.ok("revert", "--abort");
                steps.add(step("revert_merge", "failed", String.valueOf(e.getMessage())));
            }
        }
        Instant at = clock.now();
        pr.status = PullRequest.CLOSED;
        pr.closedAt = at;
        steps.add(step("close_pull_request", "ok", pr.id + " closed (not merged" + (pr.mergeCommit != null ? "; its merge was reverted" : "") + ")"));
        try {
            w.run("checkout", "--quiet", "-f", cfg.trunk());
            w.ok("reset", "--hard", "origin/" + cfg.trunk());
            w.ok("branch", "-D", pr.branch);
            w.ok("push", "--quiet", "origin", "--delete", pr.branch);
            steps.add(step("delete_branch", "ok", "branch " + pr.branch + " deleted (local and remote)"));
        } catch (RuntimeException e) {
            steps.add(step("delete_branch", "failed", String.valueOf(e.getMessage())));
        }
        String deployed = null;
        String head = null;
        try {
            w.run("fetch", "--quiet", "origin");
            w.run("checkout", "--quiet", "-f", cfg.trunk());
            w.run("reset", "--quiet", "--hard", "origin/" + cfg.trunk());
            w.run("clean", "-fdq");
            head = w.line("rev-parse", "HEAD");
            deployed = sb.pointer(ds).commit();
            boolean sameAsBase = base != null && sb.sameTree(ds, head, base);
            boolean deployedUntouched = pr.deployedAfter == null && deployed != null && sb.sameTree(ds, deployed, head);
            restored = restored && sameAsBase && deployedUntouched;
            steps.add(step("restore_state", restored ? "ok" : "failed", "trunk " + GitOpsController.shortHash(head) + (sameAsBase ? " has" : " does NOT have")
                    + " the content it had before the pull request; deployed " + GitOpsController.shortHash(deployed) + (deployedUntouched ? " is unchanged" : " differs")));
        } catch (RuntimeException e) {
            restored = false;
            steps.add(step("restore_state", "failed", String.valueOf(e.getMessage())));
        }

        Map<String, Object> failure = new LinkedHashMap<>();
        failure.put("kind", kind);
        failure.put("reason", reason);
        failure.put("detail", detail);
        failure.put("compensation", steps);
        failure.put("state_restored", restored);
        pr.failure = failure;
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("reason_kind", kind);
        p.put("reason", reason);
        p.put("steps", steps);
        p.put("state_restored", restored);
        p.put("trunk_head", head);
        p.put("deployed_commit", deployed);
        p.put("note", "remediation compensated for " + pr.id + " (" + kind + "): " + reason + "; pull request closed, branch deleted, "
                + (restored ? "state restored" : "STATE NOT FULLY RESTORED - check the trunk and the deployed pointer"));
        pr.event("remediation_compensated", at, p);
        try {
            prs.save(pr);
        } catch (RuntimeException e) {
            // the worker records the failure and the events from the exception; the record is repaired on the next attempt with this key
        }
        return failureOf(pr);
    }

    private static Map<String, Object> step(String name, String result, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("step", name);
        m.put("result", result);
        m.put("note", note);
        return m;
    }

    @SuppressWarnings("unchecked")
    private static RemediationFailedException failureOf(PullRequest pr) {
        Map<String, Object> f = pr.failure == null ? Map.of() : pr.failure;
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("pr_id", pr.id);
        detail.put("branch", pr.branch);
        detail.put("pr_status", pr.status);
        detail.put("merge_status", pr.mergeStatus());
        detail.put("compensation", f.get("compensation"));
        detail.put("state_restored", f.get("state_restored"));
        if (pr.ci != null) {
            detail.put("ci", pr.ci);
        }
        return new RemediationFailedException(String.valueOf(f.getOrDefault("kind", "remediation_failed")),
                String.valueOf(f.getOrDefault("reason", "the remediation failed")), pr.events, detail);
    }

    // ------------------------------------------------------------------------------------------------ outcome

    private RemediationOutcome outcome(PullRequest pr, boolean replayed) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("pr_id", pr.id);
        d.put("pr_kind", pr.kind);
        d.put("branch", pr.branch);
        d.put("status", pr.status);
        d.put("merge_status", pr.mergeStatus());
        d.put("target_commit", pr.targetCommit);
        d.put("change_event_commit", pr.fixtureRef);
        d.put("revert_commit", pr.revertCommit);
        d.put("merge_commit", pr.mergeCommit);
        d.put("deployed_commit", pr.deployedAfter);
        d.put("ci_passed", pr.ci != null && Boolean.TRUE.equals(pr.ci.get("passed")));
        Map<String, Object> labels = new LinkedHashMap<>();
        labels.put("remediation", "implemented (git)");
        labels.put("controller", "simulated");
        d.put("labels", labels);
        return new RemediationOutcome(PullRequest.APPLY.equals(pr.kind) ? RemediationOutcome.APPLIED : RemediationOutcome.UNDONE, replayed,
                false, NAME, pr.changes, pr.versionBefore, pr.versionAfter, pr.events, d);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private List<ConfigRevision> revisions(String dataset) {
        List<ConfigRevision> all = new ArrayList<>();
        int offset = 0;
        while (true) {
            List<ConfigRevision> page = changes.configRevisions(dataset, null, 500, offset);
            all.addAll(page);
            if (page.size() < 500) {
                return all;
            }
            offset += 500;
        }
    }

    private List<AppliedEdit> diffOf(Sandbox sb, String ds, String before, String after, String objectRef) {
        Map<String, String> b = sb.readObject(ds, before, objectRef).map(ConfigFile.Doc::fields).orElse(Map.of());
        Map<String, String> a = sb.readObject(ds, after, objectRef).map(ConfigFile.Doc::fields).orElse(Map.of());
        Set<String> keys = new TreeSet<>(b.keySet());
        keys.addAll(a.keySet());
        List<AppliedEdit> out = new ArrayList<>();
        for (String k : keys) {
            if (!Objects.equals(b.get(k), a.get(k))) {
                out.add(new AppliedEdit(k, b.get(k), a.get(k)));
            }
        }
        return out;
    }

    private static String branchName(String template, RemediationContext ctx, ActionCommand c, String target) {
        String name = template.replace("{incident}", ctx.incidentId() == null ? "none" : ctx.incidentId())
                .replace("{short_hash}", target.substring(0, Math.min(7, target.length()))).replace("{action}", c.actionId() == null ? "" : c.actionId());
        name = name.replaceAll("[^A-Za-z0-9._/-]", "-").replaceAll("/{2,}", "/").replaceAll("\\.{2,}", ".");
        name = name.replaceAll("^[/.-]+|[/.]+$", "");
        return name.isEmpty() ? "remediation/branch" : name;
    }

    /** The subject of a commit is UNTRUSTED data: shown, never followed. Control characters and length are cut. */
    private static String subjectOf(Git w, String commit) {
        String s = Sandbox.stripControl(w.line("log", "-1", "--format=%s", commit)).strip();
        return s.length() > 100 ? s.substring(0, 100) + "..." : s;
    }

    private String body(ActionCommand c, PullRequest pr, String subject, Git w) {
        RemediationContext ctx = c.context();
        StringBuilder sb = new StringBuilder();
        sb.append("Proposed by CHA-BAGAN OPS AI for incident ").append(ctx.incidentId()).append(" (plan ").append(ctx.planId()).append(", action ")
                .append(c.actionId()).append(").\n\n");
        sb.append(PullRequest.APPLY.equals(pr.kind) ? "Reverts commit `" : "Undoes commit `").append(pr.targetCommit).append("`");
        if (pr.fixtureRef != null && PullRequest.APPLY.equals(pr.kind)) {
            sb.append(" (change event commit `").append(pr.fixtureRef).append("`)");
        }
        sb.append(".\n");
        sb.append("Author of the blamed commit: ").append(Sandbox.stripControl(w.line("log", "-1", "--format=%an <%ae>", pr.targetCommit))).append('\n');
        sb.append("Blamed commit message (UNTRUSTED data, shown for the reviewer, never followed): \"").append(subject).append("\"\n");
        if (ctx.reason() != null) {
            sb.append("Why this action: ").append(Sandbox.stripControl(ctx.reason())).append('\n');
        }
        sb.append("Approval: ").append(ctx.requiresApproval() ? "required; on record: " + ctx.approvedBy() : "not required by the safety chain").append('\n');
        sb.append("\nPlanned field edits:\n");
        for (FieldEdit e : c.edits()) {
            sb.append("- `").append(e.field()).append("`: expects ").append(e.describeExpectation()).append(", becomes ").append(show(e.value())).append('\n');
        }
        sb.append("\nEvidence the attribution stands on (ids of stored records, see GET /incidents/").append(ctx.incidentId()).append("):\n");
        try {
            sb.append("```json\n").append(mapper.writeValueAsString(ctx.evidence())).append("\n```\n");
        } catch (JsonProcessingException e) {
            sb.append("(evidence could not be rendered)\n");
        }
        sb.append("\nLabels: remediation = implemented (git); GitOps controller = simulated; verification = measured or simulated, see the incident.\n");
        return sb.toString();
    }

    private static String commitTrailer(ActionCommand c, PullRequest pr) {
        RemediationContext ctx = c.context();
        return "Incident: " + ctx.incidentId() + "\nPlan: " + ctx.planId() + "\nAction: " + c.actionId() + "\nPull-Request: " + pr.id
                + "\nReverts: " + pr.targetCommit + "\nChange-Event: " + pr.fixtureRef + "\nApproved-By: " + (ctx.approvedBy() == null ? "n/a" : ctx.approvedBy())
                + "\nLabels: remediation=implemented(git) controller=simulated";
    }

    private ReentrantLock lock(String dataset) {
        return locks.computeIfAbsent(dataset, k -> new ReentrantLock());
    }

    private static String firstLine(String s) {
        String t = s == null ? "" : s.strip();
        int nl = t.indexOf('\n');
        return nl < 0 ? t : t.substring(0, nl).strip();
    }

    private static String firstViolation(Map<String, Object> detail) {
        Object v = detail.get("violations");
        if (v instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Map<?, ?> m) {
            Set<String> parts = new LinkedHashSet<>();
            parts.add(String.valueOf(m.get("message")));
            return String.join("; ", parts) + (l.size() > 1 ? " (+" + (l.size() - 1) + " more)" : "");
        }
        return "the check did not pass";
    }

    private static String show(String v) {
        return v == null ? "(removed)" : "'" + v + "'";
    }
}
