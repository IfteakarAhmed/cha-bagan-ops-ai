package com.chabagan.ops.core.slo;

import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.slo.SloConfig.ExclusionRule;
import com.chabagan.ops.core.slo.SloConfig.ServiceSlo;
import com.chabagan.ops.core.slo.SliResult.PathResult;
import com.chabagan.ops.core.slo.SliResult.RuleResult;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The indicator from request observations. One pass records, per request, which rules match it; any subset of
 * rules can then be applied or left out without another pass (that is how "without each rule" is computed).
 */
final class RequestPath {

    private RequestPath() {
    }

    /** total and errors of the requests that match exactly one set of rules (a bit mask). */
    private record Cell(long total, long errors) {
        Cell plus(boolean error) {
            return new Cell(total + 1, errors + (error ? 1 : 0));
        }
    }

    static PathResult compute(ServiceSlo slo, List<ExclusionRule> rules, List<RequestObservation> rows) {
        if (rules.size() > 62) {
            throw new IllegalArgumentException("at most 62 exclusion rules are supported");
        }
        List<Exclusion> specs = rules.stream().map(ExclusionFactory::create).toList();
        Map<Long, Cell> byMask = new HashMap<>();
        long total = 0;
        for (RequestObservation r : rows) {
            if (!slo.service().equals(r.service())) {
                continue;
            }
            long mask = 0;
            for (int i = 0; i < specs.size(); i++) {
                if (specs.get(i).matches(r)) {
                    mask |= 1L << i;
                }
            }
            boolean error = r.outcome() != null && slo.failureOutcomes().contains(r.outcome());
            byMask.merge(mask, new Cell(1, error ? 1 : 0), (a, b) -> a.plus(error));
            total++;
        }
        if (total == 0) {
            return new PathResult("requests", false, "no request observations for service '" + slo.service() + "'",
                    null, List.of(), 0, null, List.of());
        }
        long enabled = 0;
        for (int i = 0; i < rules.size(); i++) {
            if (rules.get(i).enabled()) {
                enabled |= 1L << i;
            }
        }
        Indicator raw = indicator(byMask, 0, slo.objective());
        Indicator visible = indicator(byMask, enabled, slo.objective());
        List<RuleResult> out = new ArrayList<>();
        for (int i = 0; i < rules.size(); i++) {
            long bit = 1L << i;
            long matched = 0;
            long matchedErrors = 0;
            for (Map.Entry<Long, Cell> e : byMask.entrySet()) {
                if ((e.getKey() & bit) != 0) {
                    matched += e.getValue().total();
                    matchedErrors += e.getValue().errors();
                }
            }
            Indicator without = indicator(byMask, enabled & ~bit, slo.objective());
            out.add(new RuleResult(rules.get(i).id(), rules.get(i).enabled(), specs.get(i).describe(), matched,
                    matchedErrors, specs.get(i).explain(matched), without));
        }
        return new PathResult("requests", true, null, raw, out, raw.total() - visible.total(), visible, List.of());
    }

    /** The indicator over requests matched by none of the rules in {@code applied}. */
    private static Indicator indicator(Map<Long, Cell> byMask, long applied, double objective) {
        long total = 0;
        long errors = 0;
        for (Map.Entry<Long, Cell> e : byMask.entrySet()) {
            if ((e.getKey() & applied) == 0) {
                total += e.getValue().total();
                errors += e.getValue().errors();
            }
        }
        return Indicator.of(errors, total, objective);
    }
}
