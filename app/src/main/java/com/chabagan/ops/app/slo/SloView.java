package com.chabagan.ops.app.slo;

import com.chabagan.ops.core.slo.SloConfig;
import com.chabagan.ops.core.slo.SloConfig.ExclusionRule;
import com.chabagan.ops.core.slo.SloConfig.LadderTier;
import com.chabagan.ops.core.slo.SloConfig.ServiceSlo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The configuration as it is shown by GET /slo and recorded in change events. */
public final class SloView {

    private SloView() {
    }

    /** Full view: every service, rule and ladder tier with the thresholds applied. */
    public static Map<String, Object> full(SloConfig c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("long_window_assumption", c.longWindowAssumption().text());
        m.put("long_window_assumption_meaning", c.longWindowAssumption().meaning());
        List<Map<String, Object>> services = new ArrayList<>();
        for (ServiceSlo s : c.services().values()) {
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("service", s.service());
            sm.put("edge_path", s.edgePath());
            sm.put("measured_at", s.measuredAt());
            sm.put("objective", s.objective());
            sm.put("error_budget_fraction", 1.0 - s.objective());
            sm.put("window_days", s.windowDays());
            sm.put("budgeting_method", s.budgetingMethod().text());
            sm.put("page_threshold", pageThreshold(c));
            services.add(sm);
        }
        m.put("services", services);
        List<Map<String, Object>> rules = new ArrayList<>();
        for (ExclusionRule r : c.exclusions()) {
            Map<String, Object> rm = new LinkedHashMap<>();
            rm.put("id", r.id());
            rm.put("enabled", r.enabled());
            rm.put("description", r.description());
            rm.put("match", r.match());
            rules.add(rm);
        }
        m.put("exclusions", rules);
        m.put("burn_rate_ladder", ladder(c));
        return m;
    }

    /** Compact view for change events: the values a reviewer compares before and after. */
    public static Map<String, Object> summary(SloConfig c) {
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Object> services = new LinkedHashMap<>();
        for (ServiceSlo s : c.services().values()) {
            services.put(s.service(), Map.of("objective", s.objective(), "window_days", s.windowDays(),
                    "budgeting_method", s.budgetingMethod().text()));
        }
        m.put("services", services);
        Map<String, Object> ex = new LinkedHashMap<>();
        c.exclusions().forEach(r -> ex.put(r.id(), r.enabled()));
        m.put("exclusions", ex);
        m.put("long_window_assumption", c.longWindowAssumption().text());
        return m;
    }

    private static List<Map<String, Object>> ladder(SloConfig c) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (LadderTier t : c.ladder()) {
            Map<String, Object> tm = new LinkedHashMap<>();
            tm.put("tier", t.tier());
            tm.put("long", t.longText());
            tm.put("short", t.shortText());
            tm.put("factor", t.factor());
            tm.put("action", t.action());
            out.add(tm);
        }
        return out;
    }

    /** The factor of the most urgent paging tier: the burn that wakes a human. */
    private static Double pageThreshold(SloConfig c) {
        return c.ladder().stream().filter(t -> "page".equals(t.action())).sorted(java.util.Comparator.comparingInt(LadderTier::tier))
                .map(LadderTier::factor).findFirst().orElse(null);
    }
}
