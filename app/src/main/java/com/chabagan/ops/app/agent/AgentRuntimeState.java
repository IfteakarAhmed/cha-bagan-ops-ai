package com.chabagan.ops.app.agent;

import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.core.audit.AuditStore;
import com.chabagan.ops.core.incident.EventTypes;
import com.chabagan.ops.core.observe.Clock;
import com.chabagan.ops.core.safety.AutonomyOverrides;
import com.chabagan.ops.core.safety.Level;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * The kill switch and the per-incident autonomy level, as the recorded events say they are. The latest
 * {@code kill_switch_changed} on the platform stream and the latest {@code autonomy_changed} on the incident stream win.
 * Because they are events, they survive a restart and are visible in the history.
 */
@Component
public class AgentRuntimeState implements AutonomyOverrides {

    public static final String PLATFORM_STREAM = "platform:agent";

    private final AuditStore events;
    private final Clock clock;

    public AgentRuntimeState(AuditStore events, Clock clock) {
        this.events = events;
        this.clock = clock;
    }

    @Override
    public boolean killSwitch() {
        return events.latest(PLATFORM_STREAM, EventTypes.KILL_SWITCH_CHANGED)
                .map(e -> Boolean.TRUE.equals(e.payload().get("on"))).orElse(false);
    }

    @Override
    public Optional<Level> levelFor(String incidentId) {
        return events.latest(IncidentProjector.stream(incidentId), EventTypes.AUTONOMY_CHANGED)
                .map(e -> Level.parse(String.valueOf(e.payload().get("to"))));
    }

    public Map<String, Object> setKillSwitch(boolean on, String reason, Actor who) {
        boolean before = killSwitch();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("on", on);
        p.put("before", before);
        p.put("reason", reason);
        p.put("note", "kill switch " + (on ? "ON: every incident is at L0 (observe only)" : "OFF") + " - " + reason);
        var e = events.append(PLATFORM_STREAM, "platform", EventTypes.KILL_SWITCH_CHANGED, p, who.actor(), who.role(), clock.now());
        return Map.of("kill_switch", on, "before", before, "event_id", e.id(), "recorded_by", who.actor());
    }
}
