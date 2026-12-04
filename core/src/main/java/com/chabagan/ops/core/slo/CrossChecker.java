package com.chabagan.ops.core.slo;

import com.chabagan.ops.core.slo.SliResult.CrossCheck;
import com.chabagan.ops.core.slo.SliResult.Discrepancy;
import com.chabagan.ops.core.slo.SliResult.PathResult;
import java.util.ArrayList;
import java.util.List;

/** Compares the two computation paths field by field. Any difference is listed with both values. */
final class CrossChecker {

    private CrossChecker() {
    }

    static CrossCheck compare(PathResult rows, PathResult metrics) {
        if (!rows.available() || !metrics.available()) {
            String why = !rows.available() && !metrics.available() ? "neither path has data"
                    : !rows.available() ? "request path unavailable: " + rows.note()
                    : "metric path unavailable: " + metrics.note();
            return new CrossCheck(false, false, why, List.of());
        }
        List<Discrepancy> out = new ArrayList<>();
        add(out, "raw_total", rows.raw().total(), metrics.raw().total());
        add(out, "raw_errors", rows.raw().errors(), metrics.raw().errors());
        add(out, "user_visible_total", rows.userVisible().total(), metrics.userVisible().total());
        add(out, "user_visible_errors", rows.userVisible().errors(), metrics.userVisible().errors());
        for (int i = 0; i < rows.rules().size() && i < metrics.rules().size(); i++) {
            var a = rows.rules().get(i);
            var b = metrics.rules().get(i);
            add(out, "removed[" + a.rule() + "]", a.removed(), b.removed());
            add(out, "removed_errors[" + a.rule() + "]", a.removedErrors(), b.removedErrors());
        }
        boolean match = out.isEmpty();
        return new CrossCheck(true, match, match ? "both paths agree on every count"
                : out.size() + " field(s) differ between the request rows and the metric series", out);
    }

    private static void add(List<Discrepancy> out, String field, long rows, long metrics) {
        if (rows != metrics) {
            out.add(new Discrepancy(field, rows, metrics));
        }
    }
}
