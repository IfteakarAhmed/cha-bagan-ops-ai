package com.chabagan.ops.core.safety;

import java.util.List;

/** What the chain decided for one action: every verdict it reached, the refusal (if any) and the holds. */
public record Decision(List<Verdict> verdicts, Verdict refusal, List<Verdict> holds) {

    public static final String REFUSED = "refused";
    public static final String HELD = "held";
    public static final String ALLOWED = "allowed";

    public boolean refused() {
        return refusal != null;
    }

    public boolean held() {
        return refusal == null && !holds.isEmpty();
    }

    public String outcome() {
        return refused() ? REFUSED : held() ? HELD : ALLOWED;
    }

    /** May the action run? Not when refused; held actions run only with an approval on record. */
    public boolean executable(boolean approved) {
        return !refused() && (holds.isEmpty() || approved);
    }

    /** The first guard that held the action, in chain order, or null. */
    public String heldBy() {
        return holds.isEmpty() ? null : holds.get(0).guard();
    }

    public boolean heldByAny(String... guards) {
        for (Verdict h : holds) {
            for (String g : guards) {
                if (h.guard().equals(g)) {
                    return true;
                }
            }
        }
        return false;
    }
}
