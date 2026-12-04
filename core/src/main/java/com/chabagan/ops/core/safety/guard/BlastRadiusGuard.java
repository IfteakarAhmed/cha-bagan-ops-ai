package com.chabagan.ops.core.safety.guard;

import com.chabagan.ops.core.safety.GateContext;
import com.chabagan.ops.core.safety.Guard;
import com.chabagan.ops.core.safety.Verdict;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Hold an action whose blast radius is wider than the configured limit (scope order and service count). */
public final class BlastRadiusGuard implements Guard {

    @Override
    public String id() {
        return "blast_radius";
    }

    @Override
    public Verdict check(GateContext c, List<Verdict> earlier) {
        var limit = c.config().blastRadius();
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("scope", c.scope());
        ev.put("services", c.services());
        ev.put("max_scope", limit.maxScope());
        ev.put("max_services", limit.maxServices());
        if (c.scope() == null) {
            return Verdict.hold(id(), "No blast radius is recorded for this incident, so its reach is unknown.", ev);
        }
        int rank = limit.scopeOrder().indexOf(c.scope());
        int max = limit.scopeOrder().indexOf(limit.maxScope());
        if (rank < 0) {
            return Verdict.hold(id(), "Scope " + c.scope() + " is not in the configured scope order.", ev);
        }
        if (rank > max) {
            return Verdict.hold(id(), "Blast radius is " + c.scope() + " across " + c.services().size()
                    + " service(s); the limit is " + limit.maxScope() + ".", ev);
        }
        if (limit.maxServices() > 0 && c.services().size() > limit.maxServices()) {
            return Verdict.hold(id(), "Blast radius reaches " + c.services().size() + " services; the limit is "
                    + limit.maxServices() + ".", ev);
        }
        return Verdict.pass(id(), "Blast radius " + c.scope() + " is within the limit.", ev);
    }
}
