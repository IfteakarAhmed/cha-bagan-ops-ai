package com.chabagan.ops.core.attribution;

import com.chabagan.ops.core.observe.MetricKind;
import com.chabagan.ops.core.observe.MetricSample;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small readers over untrusted values: JSON message keys, Envoy cluster names, series totals. */
public final class Signals {

    private Signals() {
    }

    /**
     * The value of a top-level key in a JSON log message, as text, or null. A regular expression, not a parser: the
     * message is untrusted data and only the named keys are read; nothing in it is interpreted further.
     */
    static String jsonField(String message, String key) {
        if (message == null || key == null) {
            return null;
        }
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(?:\"((?:[^\"\\\\]|\\\\.)*)\"|(-?\\d+(?:\\.\\d+)?))")
                .matcher(message);
        if (!m.find()) {
            return null;
        }
        return m.group(1) != null ? m.group(1) : m.group(2);
    }

    static String firstJsonField(String message, List<String> keys) {
        if (keys == null) {
            return null;
        }
        for (String k : keys) {
            String v = jsonField(message, k);
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    /**
     * The service host of an Envoy cluster name or address: {@code outbound|8080||ledger-service.payments.svc.cluster.local}
     * gives {@code ledger-service}; a plain {@code ledger-service} stays as it is. Exact text, never a fuzzy match.
     */
    static String host(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String s = value.trim();
        int bar = s.lastIndexOf('|');
        if (bar >= 0) {
            s = s.substring(bar + 1);
        }
        int colon = s.indexOf(':');
        if (colon >= 0) {
            s = s.substring(0, colon);
        }
        int dot = s.indexOf('.');
        if (dot > 0) {
            s = s.substring(0, dot);
        }
        return s.isBlank() ? null : s;
    }

    static Integer intOrNull(Object o) {
        if (o instanceof Number n) {
            return n.intValue();
        }
        if (o instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /** One series reduced to a single value over the data. */
    public record SeriesTotal(String seriesId, String name, Map<String, String> labels, double value) {
    }

    /**
     * Per-series totals: a window total is summed, a counter contributes its increase (a drop is a reset: the new
     * value counts from zero), a gauge its maximum. Scrape gaps (null values) are skipped, never filled in.
     */
    public static List<SeriesTotal> totals(List<MetricSample> samples) {
        Map<String, List<MetricSample>> bySeries = new LinkedHashMap<>();
        for (MetricSample s : samples) {
            bySeries.computeIfAbsent(s.seriesId(), k -> new ArrayList<>()).add(s);
        }
        List<SeriesTotal> out = new ArrayList<>();
        for (List<MetricSample> ss : bySeries.values()) {
            MetricSample first = ss.get(0);
            List<MetricSample> sorted = new ArrayList<>(ss);
            sorted.sort(Comparator.comparing(MetricSample::windowStart));
            double total = 0;
            if (first.kind() == MetricKind.WINDOW_TOTAL) {
                for (MetricSample s : sorted) {
                    total += s.value() == null ? 0 : s.value();
                }
            } else if (first.kind() == MetricKind.GAUGE) {
                total = sorted.stream().filter(s -> s.value() != null).mapToDouble(MetricSample::value).max().orElse(0);
            } else {
                Double prev = null;
                for (MetricSample s : sorted) {
                    if (s.value() == null) {
                        continue;
                    }
                    if (prev != null) {
                        total += s.value() >= prev ? s.value() - prev : s.value();
                    }
                    prev = s.value();
                }
            }
            out.add(new SeriesTotal(first.seriesId(), first.name(), first.labels(), total));
        }
        return out;
    }
}
