package com.chabagan.ops.core.slo;

import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses config durations such as {@code 5m}, {@code 1h}, {@code 3d}. */
public final class Durations {

    private static final Pattern P = Pattern.compile("(\\d+)\\s*([smhd])");

    private Durations() {
    }

    public static Duration parse(String text) {
        Matcher m = P.matcher(text == null ? "" : text.trim());
        if (!m.matches()) {
            throw new IllegalArgumentException("duration must look like 5m, 1h or 3d, got '" + text + "'");
        }
        long n = Long.parseLong(m.group(1));
        return switch (m.group(2)) {
            case "s" -> Duration.ofSeconds(n);
            case "m" -> Duration.ofMinutes(n);
            case "h" -> Duration.ofHours(n);
            default -> Duration.ofDays(n);
        };
    }
}
