package com.chabagan.ops.app.safety;

/** The detail kind of a guard refusal: the self-heal conflict has its own name, every other guard uses its id. */
public final class PlanKinds {

    private PlanKinds() {
    }

    public static String kind(String guard) {
        return "self_heal_owner".equals(guard) ? "self_heal_conflict" : guard;
    }
}
