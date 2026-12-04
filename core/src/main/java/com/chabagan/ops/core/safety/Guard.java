package com.chabagan.ops.core.safety;

import java.util.List;

/**
 * One link of the safety chain. A guard knows only its own rule: it reads the {@link GateContext} and the verdicts of
 * the guards before it, and answers. It never calls another guard, so adding a guard edits no existing one.
 * Implementations live in {@code core.safety.guard}, have a no-argument constructor and a stable {@link #id()}.
 */
public interface Guard {

    /** The name a refusal or hold carries, and the name used in {@code safety.chain}. */
    String id();

    Verdict check(GateContext context, List<Verdict> earlier);
}
