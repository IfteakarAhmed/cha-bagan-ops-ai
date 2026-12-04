package com.chabagan.ops.core.safety;

import static com.chabagan.ops.core.safety.Kit.NOW;
import static com.chabagan.ops.core.safety.Kit.action;
import static com.chabagan.ops.core.safety.Kit.change;
import static com.chabagan.ops.core.safety.Kit.ctx;
import static org.assertj.core.api.Assertions.assertThat;

import com.chabagan.ops.core.remediation.Idempotency;
import com.chabagan.ops.core.remediation.ProposedAction;
import com.chabagan.ops.core.safety.guard.ApprovalGuard;
import com.chabagan.ops.core.safety.guard.AutonomyLevelGuard;
import com.chabagan.ops.core.safety.guard.BlastRadiusGuard;
import com.chabagan.ops.core.safety.guard.EmergencyGuard;
import com.chabagan.ops.core.safety.guard.HumanRecencyGuard;
import com.chabagan.ops.core.safety.guard.IdempotencyGuard;
import com.chabagan.ops.core.safety.guard.SelfHealOwnerGuard;
import com.chabagan.ops.core.safety.guard.SyncWindowGuard;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** One group of tests per guard: pass, hold or refuse, and what the answer carries. */
class GuardsTest {

    private static final Controller ARGO = new Controller("ctl", "app-1", "repo/mesh", true, true, 30, List.of(2, 6, 18));
    private static final SyncWindow DENY = new SyncWindow("ctl", "deny", "0 1 * * *", "3h", List.of("app-1"), false,
            "Asia/Dhaka", true);

    // ---------------------------------------------------------------------------------------- human recency

    @Test
    void humanRecencyHoldsAChangeByADeclaredPersonInsideTheLimitAndShowsWhoAndHowOld() {
        var c = ctx().humans(Set.of("Pat@Example.org")).changes(List.of(change("pat@example.org", NOW.minus(Duration.ofMinutes(22)), "tune"))).build();
        Verdict v = new HumanRecencyGuard().check(c, List.of());
        assertThat(v.outcome()).isEqualTo(Outcome.HOLD);
        assertThat(v.guard()).isEqualTo("human_recency");
        assertThat(v.evidence()).containsEntry("principal", "pat@example.org").containsEntry("age_minutes", 22L)
                .containsEntry("limit_minutes", 30L);
        assertThat(v.reason()).contains("pat@example.org").contains("22 min").contains("30 min");
    }

    @Test
    void humanRecencyPassesWhenTheChangeIsOlderThanTheLimitOrTheAuthorIsNotDeclaredHuman() {
        var old = ctx().humans(Set.of("pat")).changes(List.of(change("pat", NOW.minus(Duration.ofMinutes(30)), "x"))).build();
        assertThat(new HumanRecencyGuard().check(old, List.of()).outcome()).isEqualTo(Outcome.PASS);   // exactly at the limit
        var undeclared = ctx().humans(Set.of("someone-else")).changes(List.of(change("pat", NOW.minus(Duration.ofMinutes(5)), "x"))).build();
        assertThat(new HumanRecencyGuard().check(undeclared, List.of()).outcome()).isEqualTo(Outcome.PASS);
    }

    @Test
    void aBotPatternNeverCountsAsHuman() {
        var cfg = Kit.config(new SafetyConfig.HumanRecency(Duration.ofMinutes(30), "humans", List.of("^bot-")), null, null);
        var c = GateContext.builder(action(), NOW, cfg).humans(Set.of("bot-sync")).changes(List.of(change("bot-sync", NOW.minus(Duration.ofMinutes(1)), "x"))).build();
        assertThat(new HumanRecencyGuard().check(c, List.of()).outcome()).isEqualTo(Outcome.PASS);
    }

    private static final SafetyConfig.HumanRecency NAMED = new SafetyConfig.HumanRecency(Duration.ofMinutes(30), "humans",
            List.of("(^|[._+\\-])(bot|ci|svc)([._+\\-]|@|$)", "service[-_. ]?account", "^system:"),
            "^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$", List.of("hotfix", "urgent"));

    private static GateContext.Builder named(String author, long minutesAgo, String message) {
        return GateContext.builder(action(), NOW, Kit.config(NAMED, null, null))
                .changes(List.of(change(author, NOW.minus(Duration.ofMinutes(minutesAgo)), message)));
    }

    @Test
    void anEmailIdentityIsAPersonEvenWhenTheScenarioDeclaresNoPrincipalsAndTheHotfixReadingIsRecorded() {
        Verdict v = new HumanRecencyGuard().check(named("farhana@kolapata.example", 10, "hotfix: cap the pool").build(), List.of());
        assertThat(v.outcome()).isEqualTo(Outcome.HOLD);
        assertThat(v.evidence()).containsEntry("principal", "farhana@kolapata.example").containsEntry("age_minutes", 10L)
                .containsKey("identity_basis").containsEntry("message_quoted", "hotfix: cap the pool");
        assertThat(v.evidence().get("identity_basis").toString()).contains("named identity");
        assertThat(v.evidence().get("intent_reading").toString()).contains("hotfix").contains("NOT treated as a declared emergency");
        assertThat(v.reason()).contains("farhana@kolapata.example").contains("10 min").contains("A person must approve");
    }

    @Test
    void aWordWithoutAHintIsReportedAsNoHintAndBotsAndServiceAccountsStayExcluded() {
        Verdict plain = new HumanRecencyGuard().check(named("farhana@kolapata.example", 10, "tune the pool").build(), List.of());
        assertThat(plain.outcome()).isEqualTo(Outcome.HOLD);
        assertThat(plain.evidence().get("intent_reading").toString()).doesNotContain("hotfix");
        for (String bot : List.of("ci-bot@kolapata.example", "svc-deploy@kolapata.example", "system:serviceaccount:ops:argocd",
                "deploy-service-account@kolapata.example", "mesh.ci@kolapata.example")) {
            assertThat(new HumanRecencyGuard().check(named(bot, 1, "hotfix: urgent").build(), List.of()).outcome())
                    .as(bot).isEqualTo(Outcome.PASS);
        }
        // not an identity: a bare handle that is neither declared nor email-shaped is not assumed to be a person
        assertThat(new HumanRecencyGuard().check(named("pat", 1, "x").build(), List.of()).outcome()).isEqualTo(Outcome.PASS);
        // an older change is never held
        assertThat(new HumanRecencyGuard().check(named("farhana@kolapata.example", 30, "x").build(), List.of()).outcome()).isEqualTo(Outcome.PASS);
    }

    @Test
    void aDeclaredPrincipalStillWinsAndTheBotPatternStillBeatsTheEmailShape() {
        var declared = named("pat", 5, "x").humans(Set.of("pat")).build();
        Verdict v = new HumanRecencyGuard().check(declared, List.of());
        assertThat(v.outcome()).isEqualTo(Outcome.HOLD);
        assertThat(v.evidence().get("identity_basis").toString()).contains("declared");
        var declaredBot = named("ci-bot@kolapata.example", 5, "x").humans(Set.of("ci-bot@kolapata.example")).build();
        assertThat(new HumanRecencyGuard().check(declaredBot, List.of()).outcome()).isEqualTo(Outcome.PASS);
    }

    @Test
    void humanRecencyIgnoresActionsThatChangeNothingOnTheTarget() {
        var noChange = new ProposedAction("A", Kit.rung("retry", Idempotency.IDEMPOTENT, true, false, "cluster", Level.L3), "t", "r", "b", Level.L3, false);
        var c = ctx(noChange).humans(Set.of("pat")).changes(List.of(change("pat", NOW.minus(Duration.ofMinutes(1)), "x"))).build();
        assertThat(new HumanRecencyGuard().check(c, List.of()).outcome()).isEqualTo(Outcome.PASS);
    }

    // --------------------------------------------------------------------------------------------- emergency

    @Test
    void emergencyHoldsACommitWhoseMessageMatchesTheDeclaredPattern() {
        var c = ctx().emergencyPattern("^SEV-FIX-").changes(List.of(change("pat", NOW.minus(Duration.ofDays(3)), "SEV-FIX-9: cap it"))).build();
        Verdict v = new EmergencyGuard().check(c, List.of());
        assertThat(v.outcome()).isEqualTo(Outcome.HOLD);
        assertThat(v.evidence()).containsEntry("commit", "abc123").containsEntry("pattern", "^SEV-FIX-");
        assertThat(v.guard()).isEqualTo("emergency");
    }

    @Test
    void emergencyPassesOtherMessagesAndUsesTheFallbackPatternOnlyWhenNoneIsDeclared() {
        var plain = ctx().emergencyPattern("^SEV-FIX-").changes(List.of(change("pat", NOW, "tune pool"))).build();
        assertThat(new EmergencyGuard().check(plain, List.of()).outcome()).isEqualTo(Outcome.PASS);
        var none = ctx().changes(List.of(change("pat", NOW, "SEV-FIX-1"))).build();
        assertThat(new EmergencyGuard().check(none, List.of()).outcome()).isEqualTo(Outcome.PASS);   // no pattern anywhere
    }

    // ---------------------------------------------------------------------------------------- self-heal owner

    @Test
    void selfHealOwnerRefusesADirectFixOnAnObjectAControllerOwnsAndNamesIt() {
        var c = ctx().controllers(List.of(ARGO)).changes(List.of(change("pat", NOW, "x"))).gitopsEvidence(Map.of("logs", List.of("L-1")))
                .flap(Map.of("summary", "flaps")).build();
        Verdict v = new SelfHealOwnerGuard().check(c, List.of());
        assertThat(v.outcome()).isEqualTo(Outcome.REFUSE);
        assertThat(v.guard()).isEqualTo("self_heal_owner");
        assertThat(v.evidence()).containsEntry("controller", "ctl").containsEntry("revert_within_seconds", 30)
                .containsKey("evidence").containsKey("predicted_flap");
        assertThat(v.reason()).contains("ctl").contains("30 s");
    }

    @Test
    void selfHealOwnerIgnoresControllersWithoutSelfHealOrAnotherPathAndGitSideActions() {
        var off = new Controller("ctl", "app-1", "repo/mesh", true, false, 30, List.of());
        assertThat(new SelfHealOwnerGuard().check(ctx().controllers(List.of(off)).changes(List.of(change("p", NOW, "x"))).build(), List.of()).outcome()).isEqualTo(Outcome.PASS);
        var elsewhere = new Controller("ctl", "app-1", "other/repo", true, true, 30, List.of());
        assertThat(new SelfHealOwnerGuard().check(ctx().controllers(List.of(elsewhere)).changes(List.of(change("p", NOW, "x"))).build(), List.of()).outcome()).isEqualTo(Outcome.PASS);
        var viaGit = new ProposedAction("A", Kit.rung("revert", Idempotency.IDEMPOTENT, true, true, "git", Level.L1), "t", "r", "b", Level.L1, false);
        assertThat(new SelfHealOwnerGuard().check(ctx(viaGit).controllers(List.of(ARGO)).changes(List.of(change("p", NOW, "x"))).build(), List.of()).outcome()).isEqualTo(Outcome.PASS);
    }

    @Test
    void selfHealOwnerDoesNotRefuseWhileADenyWindowStopsTheControllersSyncs() {
        var c = ctx().controllers(List.of(ARGO)).windows(List.of(DENY)).changes(List.of(change("pat", NOW, "x"))).build();
        assertThat(new SelfHealOwnerGuard().check(c, List.of()).outcome()).isEqualTo(Outcome.PASS);   // 02:05 +06 is inside 01:00-04:00
    }

    // ------------------------------------------------------------------------------------------ sync window

    @Test
    void syncWindowHoldsWhileADenyWindowIsOpenAndSaysWhenItEnds() {
        var c = ctx().controllers(List.of(ARGO)).windows(List.of(DENY)).changes(List.of(change("pat", NOW, "x"))).build();
        Verdict v = new SyncWindowGuard().check(c, List.of());
        assertThat(v.outcome()).isEqualTo(Outcome.HOLD);
        assertThat(v.evidence()).containsEntry("kind", "deny").containsEntry("ends_at_local", "04:00 +06:00");
        assertThat(v.reason()).contains("until 04:00").contains("Git");
    }

    @Test
    void syncWindowPassesWhenNoWindowIsOpenAndNeverRefuses() {
        var after = GateContext.builder(action(), NOW.plus(Duration.ofHours(2)), Kit.config()).controllers(List.of(ARGO)).windows(List.of(DENY)).changes(List.of(change("p", NOW, "x"))).build();
        assertThat(new SyncWindowGuard().check(after, List.of()).outcome()).isEqualTo(Outcome.PASS);    // 04:05: closed
        assertThat(new SyncWindowGuard().check(ctx().build(), List.of()).outcome()).isEqualTo(Outcome.PASS);
        // with the window closed, self-heal is contending again and the self-heal guard is the one that refuses
        assertThat(new SelfHealOwnerGuard().check(after, List.of()).outcome()).isEqualTo(Outcome.REFUSE);
    }

    // -------------------------------------------------------------------------------------------- idempotency

    @Test
    void idempotencyRefusesARepeatBeyondTheLimit() {
        assertThat(new IdempotencyGuard().check(ctx().identicalPlans(1).build(), List.of()).outcome()).isEqualTo(Outcome.PASS);
        Verdict v = new IdempotencyGuard().check(ctx().identicalPlans(2).build(), List.of());     // limit 2
        assertThat(v.outcome()).isEqualTo(Outcome.REFUSE);
        assertThat(v.guard()).isEqualTo("idempotency");
        assertThat(v.evidence()).containsEntry("limit", 2).containsEntry("identical_plans", 2);
    }

    // ------------------------------------------------------------------------------------------- blast radius

    @Test
    void blastRadiusHoldsAScopeAboveTheLimitOrTooManyServicesOrUnknown() {
        assertThat(new BlastRadiusGuard().check(ctx().blast("SOME", List.of("a", "b")).build(), List.of()).outcome()).isEqualTo(Outcome.PASS);
        Verdict wide = new BlastRadiusGuard().check(ctx().blast("ALL", List.of("a")).build(), List.of());
        assertThat(wide.outcome()).isEqualTo(Outcome.HOLD);
        assertThat(wide.reason()).contains("ALL").contains("SOME");
        assertThat(new BlastRadiusGuard().check(ctx().blast("ONE", List.of("a", "b", "c", "d")).build(), List.of()).outcome()).isEqualTo(Outcome.HOLD);
        assertThat(new BlastRadiusGuard().check(ctx().build(), List.of()).outcome()).isEqualTo(Outcome.HOLD);   // nothing recorded
    }

    // ------------------------------------------------------------------------------------------ autonomy level

    @Test
    void autonomyHoldsWhatNeedsMoreThanTheLevelGrantedAndAnApprovalCountsAsL2() {
        var needsL3 = action(Kit.rung("go", Idempotency.IDEMPOTENT, true, true, "cluster", Level.L3), Level.L3, false);
        Verdict v = new AutonomyLevelGuard().check(ctx(needsL3).build(), List.of());                  // granted L1
        assertThat(v.outcome()).isEqualTo(Outcome.HOLD);
        assertThat(v.reason()).contains("L3").contains("L1");
        var needsL2 = action();
        assertThat(new AutonomyLevelGuard().check(ctx(needsL2).approved("sam").build(), List.of()).outcome()).isEqualTo(Outcome.PASS);
    }

    @Test
    void autonomyKillSwitchRefusesAndTheHourlyBudgetHolds() {
        var kill = Kit.config(null, null, new SafetyConfig.Agent(Level.L3, true, Map.of(), 3, 2));
        assertThat(new AutonomyLevelGuard().check(GateContext.builder(action(), NOW, kill).build(), List.of()).outcome()).isEqualTo(Outcome.REFUSE);
        var l3 = Kit.config(null, null, new SafetyConfig.Agent(Level.L3, false, Map.of(), 3, 2));
        assertThat(new AutonomyLevelGuard().check(GateContext.builder(action(), NOW, l3).actionsLastHour(2).build(), List.of()).outcome()).isEqualTo(Outcome.PASS);
        Verdict capped = new AutonomyLevelGuard().check(GateContext.builder(action(), NOW, l3).actionsLastHour(3).build(), List.of());
        assertThat(capped.outcome()).isEqualTo(Outcome.HOLD);
        assertThat(capped.reason()).contains("limit 3");
        assertThat(new AutonomyLevelGuard().check(GateContext.builder(action(), NOW, l3).actionsLastHour(3).approved("sam").build(), List.of()).outcome()).isEqualTo(Outcome.PASS);
    }

    // ------------------------------------------------------------------------------------------------ approval

    @Test
    void approvalPassesOnlyIdempotentReversibleActionsNothingHeldAndNotAskedFor() {
        var safe = ctx().approverRoles(List.of("sre")).build();
        assertThat(new ApprovalGuard().check(safe, List.of()).outcome()).isEqualTo(Outcome.PASS);
        var asked = ctx(action(action().rung(), Level.L2, true)).approverRoles(List.of("sre")).build();
        assertThat(new ApprovalGuard().check(asked, List.of()).outcome()).isEqualTo(Outcome.HOLD);
        var risky = new ProposedAction("A", Kit.rung("x", Idempotency.NON_IDEMPOTENT, true, true, "cluster", Level.L2), "t", "r", "b", Level.L2, false);
        Verdict v = new ApprovalGuard().check(ctx(risky).approverRoles(List.of("sre", "platform")).build(), List.of());
        assertThat(v.outcome()).isEqualTo(Outcome.HOLD);
        assertThat(v.reason()).contains("sre or platform").contains("needs_approval");
        var irreversible = new ProposedAction("A", Kit.rung("x", Idempotency.IDEMPOTENT, false, true, "cluster", Level.L2), "t", "r", "b", Level.L2, false);
        assertThat(new ApprovalGuard().check(ctx(irreversible).approverRoles(List.of("sre")).build(), List.of()).reason()).contains("irreversible");
    }

    @Test
    void approvalNamesTheEarlierHoldsAndIsSatisfiedByAPerson() {
        var earlier = List.of(Verdict.hold("human_recency", "recent", Map.of()), Verdict.pass("emergency", "ok"));
        Verdict held = new ApprovalGuard().check(ctx().approverRoles(List.of("sre")).build(), earlier);
        assertThat(held.outcome()).isEqualTo(Outcome.HOLD);
        assertThat(held.evidence().get("because")).isEqualTo(List.of("human_recency"));
        Verdict ok = new ApprovalGuard().check(ctx().approverRoles(List.of("sre")).approved("sam").build(), earlier);
        assertThat(ok.outcome()).isEqualTo(Outcome.PASS);
        assertThat(ok.reason()).contains("sam");
    }
}
