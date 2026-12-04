package com.chabagan.ops.core.safety;

import java.util.Optional;

/**
 * Runtime autonomy state that sits on top of config/agent.yaml: a person's kill switch and per-incident level. Both come
 * from recorded events. The model can never set either; only a person with the permission can.
 */
public interface AutonomyOverrides {

    /** True when a person pressed the kill switch (the file's own {@code kill_switch} is honoured as well). */
    boolean killSwitch();

    /** The level a person set for this incident, if any. */
    Optional<Level> levelFor(String incidentId);

    /** The config's agent settings with the runtime state applied. */
    default SafetyConfig.Agent apply(SafetyConfig.Agent base, String incidentId) {
        Level granted = incidentId == null ? base.granted() : levelFor(incidentId).orElse(base.granted());
        return new SafetyConfig.Agent(granted, base.killSwitch() || killSwitch(), base.perAction(), base.maxActionsPerHour(),
                base.maxIdenticalPlans());
    }
}
