package com.chabagan.ops.core.safety;

import com.chabagan.ops.core.slo.Durations;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

/**
 * Is a sync window open at an instant? Evaluates the five-field cron {@code schedule} in the window's time zone and
 * its {@code duration}. A schedule that cannot be read falls back to the flag the data carries, and says so.
 */
public final class CronWindow {

    /** An open window: {@code end} is null when only the data's own flag says it is open. */
    public record Open(Instant start, Instant end, boolean fromFlag) {
    }

    private CronWindow() {
    }

    public static Optional<Open> openAt(SyncWindow w, Instant now) {
        try {
            ZoneId zone = w.timezone() == null || w.timezone().isBlank() ? ZoneOffset.UTC : ZoneId.of(w.timezone());
            Duration length = Durations.parse(w.duration());
            Cron cron = Cron.parse(w.schedule());
            ZonedDateTime t = now.atZone(zone).truncatedTo(ChronoUnit.MINUTES);
            long steps = length.toMinutes();
            for (long i = 0; i <= steps; i++) {
                ZonedDateTime candidate = t.minusMinutes(i);
                if (cron.matches(candidate)) {
                    Instant start = candidate.toInstant();
                    Instant end = start.plus(length);
                    return now.isBefore(end) ? Optional.of(new Open(start, end, false)) : Optional.empty();
                }
            }
            return Optional.empty();
        } catch (RuntimeException e) {
            return Boolean.TRUE.equals(w.activeAtEnd()) ? Optional.of(new Open(null, null, true)) : Optional.empty();
        }
    }

    /** Minute, hour, day of month, month, day of week; {@code *}, lists, ranges and steps. */
    record Cron(boolean[] minute, boolean[] hour, boolean[] dom, boolean[] month, boolean[] dow, boolean domAny,
            boolean dowAny) {

        static Cron parse(String text) {
            String[] f = text == null ? new String[0] : text.trim().split("\\s+");
            if (f.length != 5) {
                throw new IllegalArgumentException("cron needs five fields: " + text);
            }
            boolean[] dow = field(f[4], 0, 7);
            dow[0] = dow[0] || dow[7];
            return new Cron(field(f[0], 0, 59), field(f[1], 0, 23), field(f[2], 1, 31), field(f[3], 1, 12), dow,
                    f[2].startsWith("*"), f[4].startsWith("*"));
        }

        boolean matches(ZonedDateTime t) {
            boolean domOk = dom[t.getDayOfMonth()];
            boolean dowOk = dow[t.getDayOfWeek().getValue() % 7];
            boolean day = domAny || dowAny ? domOk && dowOk : domOk || dowOk;
            return minute[t.getMinute()] && hour[t.getHour()] && month[t.getMonthValue()] && day;
        }

        private static boolean[] field(String spec, int lo, int hi) {
            boolean[] on = new boolean[Math.max(hi + 1, 60)];
            for (String part : spec.split(",")) {
                String range = part;
                int step = 1;
                int slash = part.indexOf('/');
                if (slash >= 0) {
                    range = part.substring(0, slash);
                    step = Integer.parseInt(part.substring(slash + 1));
                }
                int from;
                int to;
                if (range.equals("*")) {
                    from = lo;
                    to = hi;
                } else if (range.contains("-")) {
                    String[] ab = range.split("-");
                    from = Integer.parseInt(ab[0]);
                    to = Integer.parseInt(ab[1]);
                } else {
                    from = Integer.parseInt(range);
                    to = slash >= 0 ? hi : from;
                }
                if (from < lo || to > hi || from > to || step < 1) {
                    throw new IllegalArgumentException("cron field out of range: " + spec);
                }
                for (int v = from; v <= to; v += step) {
                    on[v] = true;
                }
            }
            return on;
        }
    }
}
