package com.chabagan.ops.core.safety.guard;

import com.chabagan.ops.core.safety.ChangeFact;
import com.chabagan.ops.core.safety.GateContext;
import com.chabagan.ops.core.safety.Guard;
import com.chabagan.ops.core.safety.Verdict;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Never undo a change a person made a short time ago. A principal counts as human only when the scenario declares it
 * (context key from config) and it matches none of the configured bot patterns.
 */
public final class HumanRecencyGuard implements Guard {

    @Override
    public String id() {
        return "human_recency";
    }

    @Override
    public Verdict check(GateContext c, List<Verdict> earlier) {
        var cfg = c.config().humanRecency();
        if (!c.action().rung().changesTarget()) {
            return Verdict.pass(id(), "This action changes nothing on the target.");
        }
        ChangeFact newest = null;
        Duration newestAge = null;
        for (ChangeFact ch : c.changes()) {
            if (ch.author() == null || ch.committedAt() == null || !human(ch.author(), c)) {
                continue;
            }
            Duration age = Duration.between(ch.committedAt(), c.now());
            if (age.isNegative() || age.compareTo(cfg.limit()) >= 0) {
                continue;
            }
            if (newest == null || age.compareTo(newestAge) < 0) {
                newest = ch;
                newestAge = age;
            }
        }
        if (newest == null) {
            return Verdict.pass(id(), "No person changed the target in the last " + cfg.limit().toMinutes() + " min.");
        }
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("principal", newest.author());
        ev.put("commit", newest.sha());
        ev.put("revision", newest.id());
        ev.put("target", c.action().target());
        ev.put("committed_at", newest.committedAt());
        ev.put("merged_at", newest.mergedAt());
        ev.put("synced_at", newest.syncedAt());
        ev.put("age_minutes", newestAge.toMinutes());
        ev.put("limit_minutes", cfg.limit().toMinutes());
        return Verdict.hold(id(), newest.author() + " changed " + c.action().target() + " " + newestAge.toMinutes()
                + " min ago (limit " + cfg.limit().toMinutes() + " min). A person must approve.", ev);
    }

    private static boolean human(String author, GateContext c) {
        String a = author.toLowerCase(Locale.ROOT);
        for (String bot : c.config().humanRecency().botPatterns()) {
            if (Pattern.compile(bot, Pattern.CASE_INSENSITIVE).matcher(author).find()) {
                return false;
            }
        }
        return c.humanPrincipals().stream().anyMatch(h -> h.toLowerCase(Locale.ROOT).equals(a));
    }
}
