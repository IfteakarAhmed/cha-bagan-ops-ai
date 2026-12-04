package com.chabagan.ops.core.safety.guard;

import com.chabagan.ops.core.safety.GateContext;
import com.chabagan.ops.core.safety.Guard;
import com.chabagan.ops.core.safety.Level;
import com.chabagan.ops.core.safety.Verdict;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The agent may act only at the autonomy level it has been given. Kill switch on = observe only (refused). A person's
 * approval of the exact action counts as L2. The hourly action budget limits what runs without a person.
 */
public final class AutonomyLevelGuard implements Guard {

    @Override
    public String id() {
        return "autonomy_level";
    }

    @Override
    public Verdict check(GateContext c, List<Verdict> earlier) {
        var agent = c.config().agent();
        Level required = c.action().autonomyRequired();
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("required", required.name());
        ev.put("granted", agent.granted().name());
        ev.put("kill_switch", agent.killSwitch());
        ev.put("actions_last_hour", c.actionsLastHour());
        ev.put("max_actions_per_hour", agent.maxActionsPerHour());
        if (agent.killSwitch()) {
            return Verdict.refuse(id(), "The kill switch is on: observe only (L0). Nothing is proposed or run.", ev);
        }
        Level effective = c.approved() ? Level.max(agent.granted(), Level.L2) : agent.granted();
        ev.put("effective", effective.name());
        if (!effective.atLeast(required)) {
            return Verdict.hold(id(), c.action().action() + " needs " + required + "; this incident is at "
                    + agent.granted() + ".", ev);
        }
        if (!c.approved() && agent.maxActionsPerHour() > 0 && c.actionsLastHour() >= agent.maxActionsPerHour()) {
            return Verdict.hold(id(), c.actionsLastHour() + " actions already ran in the last hour (limit "
                    + agent.maxActionsPerHour() + ").", ev);
        }
        return Verdict.pass(id(), "Level " + effective + " covers " + required + ".", ev);
    }
}
