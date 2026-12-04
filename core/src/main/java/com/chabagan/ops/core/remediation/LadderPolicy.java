package com.chabagan.ops.core.remediation;

import com.chabagan.ops.core.safety.Level;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Chooses the next rung (Strategy + Specification). Rungs are tried least invasive first; the first whose
 * conditions hold is chosen, and every rung passed over keeps its reason. The conditions are configuration: the
 * policy names no mechanism, object or scenario. A rung with {@code always} is the fallback (escalate).
 */
public final class LadderPolicy {

    private final LadderConfig config;
    private final Map<String, Level> autonomyOverrides;

    /** @param autonomyOverrides per-action levels from the agent configuration, by autonomy key */
    public LadderPolicy(LadderConfig config, Map<String, Level> autonomyOverrides) {
        this.config = config;
        this.autonomyOverrides = autonomyOverrides == null ? Map.of() : autonomyOverrides;
    }

    public LadderConfig config() {
        return config;
    }

    public LadderDecision decide(LadderFacts facts) {
        List<LadderDecision.Considered> out = new ArrayList<>();
        Rung chosen = null;
        String chosenReason = null;
        for (Rung r : config.rungs()) {
            if (chosen != null) {
                out.add(new LadderDecision.Considered(r.id(), r.level(), LadderDecision.NOT_REACHED,
                        "a less invasive rung applies, so this one is not needed"));
                continue;
            }
            String why = unmet(r.when(), facts);
            if (why == null && !r.terminal() && facts.triedRungs() != null && facts.triedRungs().containsKey(r.id())) {
                // Loop guard (scenario H): a rung that was tried and did not recover is never proposed again.
                why = "already tried and did not recover: " + facts.triedRungs().get(r.id());
                out.add(new LadderDecision.Considered(r.id(), r.level(), LadderDecision.SKIPPED, why));
                continue;
            }
            if (why == null) {
                chosen = r;
                chosenReason = fill(r.chosenBecause(), facts);
                out.add(new LadderDecision.Considered(r.id(), r.level(), LadderDecision.CHOSEN, chosenReason));
            } else {
                String skip = r.skipReason() == null || r.skipReason().isBlank() ? why : fill(r.skipReason(), facts);
                out.add(new LadderDecision.Considered(r.id(), r.level(), LadderDecision.SKIPPED, skip));
            }
        }
        if (chosen == null) {
            throw new IllegalStateException("no rung applies: the last rung must have 'always: true'");
        }
        return new LadderDecision(chosen, chosenReason, out);
    }

    /** The action for a rung and a target. */
    public ProposedAction action(Rung rung, String actionId, String target, String reason, LadderFacts facts,
            boolean approvalRequested) {
        String blast = Rung.FROM_IMPACT.equals(rung.blastRadius())
                ? (facts.scope() == null ? "unknown (no blast radius recorded)"
                        : facts.scope() + (facts.services() == null || facts.services().isEmpty() ? ""
                                : " (" + String.join(", ", facts.services()) + ")"))
                : rung.blastRadius();
        Level required = autonomyOverrides.getOrDefault(rung.autonomyKey(), rung.autonomy());
        return new ProposedAction(actionId, rung, target, reason, blast, required, approvalRequested);
    }

    /** Null when the conditions hold; else a short reason the first unmet one gives. */
    static String unmet(Rung.Conditions c, LadderFacts f) {
        if (c.always()) {
            return null;
        }
        if (c.attributed() != null && c.attributed() != f.attributed()) {
            return f.attributed() ? "the cause is attributed" : "the cause is not attributed";
        }
        if (!c.causeKinds().isEmpty() && (f.causeKind() == null || !c.causeKinds().contains(f.causeKind()))) {
            return "the cause kind is " + f.causeKind();
        }
        if (!c.mechanisms().isEmpty() && (f.mechanism() == null || !c.mechanisms().contains(f.mechanism()))) {
            return "the mechanism is " + f.mechanism();
        }
        if (!c.scopes().isEmpty() && (f.scope() == null || !c.scopes().contains(f.scope()))) {
            return "the scope is " + f.scope();
        }
        if (c.hasPreviousValue() != null && c.hasPreviousValue() != f.hasPreviousValue()) {
            return f.hasPreviousValue() ? "a previous value is recorded" : "no previous value is recorded to go back to";
        }
        return null;
    }

    static String fill(String template, LadderFacts f) {
        if (template == null) {
            return "";
        }
        return template.replace("{object}", String.valueOf(f.objectRef()))
                .replace("{mechanism}", String.valueOf(f.mechanism()))
                .replace("{field}", String.valueOf(f.field()))
                .replace("{cause_kind}", String.valueOf(f.causeKind()))
                .replace("{scope}", String.valueOf(f.scope()))
                .replace("{service}", String.valueOf(f.service()));
    }
}
