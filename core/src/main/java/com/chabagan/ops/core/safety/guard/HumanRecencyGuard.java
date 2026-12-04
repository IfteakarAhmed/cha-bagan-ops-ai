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
 * Never undo a change a person made a short time ago. An author counts as a person when the scenario declares it
 * (context key from config) or when it is a named identity of the configured shape (an email); an author matching a
 * bot pattern (merge bot, CI, service account, controller) is never a person. The hold says which basis identified
 * the author and which reading of the commit message it took: a word such as "hotfix" is a hint of intent, never
 * proof of an emergency.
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
        String newestBasis = null;
        for (ChangeFact ch : c.changes()) {
            String basis = ch.author() == null ? null : basis(ch.author(), c);
            if (basis == null || ch.committedAt() == null) {
                continue;
            }
            Duration age = Duration.between(ch.committedAt(), c.now());
            if (age.isNegative() || age.compareTo(cfg.limit()) >= 0) {
                continue;
            }
            if (newest == null || age.compareTo(newestAge) < 0) {
                newest = ch;
                newestAge = age;
                newestBasis = basis;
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
        ev.put("identity_basis", newestBasis);
        ev.put("message_quoted", newest.message());
        String reading = reading(newest, c);
        ev.put("intent_reading", reading);
        return Verdict.hold(id(), newest.author() + " changed " + c.action().target() + " " + newestAge.toMinutes()
                + " min ago (limit " + cfg.limit().toMinutes() + " min). A person must approve. Identified as a person: "
                + newestBasis + ". " + reading, ev);
    }

    /** Why the author counts as a person, or null when it does not. A bot pattern always wins. */
    private static String basis(String author, GateContext c) {
        var cfg = c.config().humanRecency();
        for (String bot : cfg.botPatterns()) {
            if (Pattern.compile(bot, Pattern.CASE_INSENSITIVE).matcher(author).find()) {
                return null;
            }
        }
        String a = author.toLowerCase(Locale.ROOT);
        if (c.humanPrincipals().stream().anyMatch(h -> h.toLowerCase(Locale.ROOT).equals(a))) {
            return "declared in the scenario's human principals (" + cfg.principalsContextKey() + ")";
        }
        if (cfg.identityPattern() != null && !cfg.identityPattern().isBlank()
                && Pattern.compile(cfg.identityPattern()).matcher(author).find()) {
            return "a named identity (matches " + cfg.identityPattern() + ") and no bot, service-account or controller pattern";
        }
        return null;
    }

    /** The reading of the commit message that was taken, stated so the operator can disagree. */
    private static String reading(ChangeFact ch, GateContext c) {
        String p = c.emergencyPattern() != null && !c.emergencyPattern().isBlank() ? c.emergencyPattern()
                : c.config().emergency().fallbackPattern();
        boolean declared = ch.emergencyFlag() || (p != null && !p.isBlank() && ch.message() != null
                && Pattern.compile(p).matcher(ch.message()).find());
        String msg = ch.message() == null ? "" : ch.message().toLowerCase(Locale.ROOT);
        String hint = c.config().humanRecency().intentHints().stream()
                .filter(h -> msg.contains(h.toLowerCase(Locale.ROOT))).findFirst().orElse(null);
        if (declared) {
            return "Reading of the message: it is a declared emergency change (" + (p == null || p.isBlank() ? "flagged" : "pattern " + p)
                    + "); the emergency guard holds it as well.";
        }
        if (hint != null) {
            return "Reading of the message: '" + hint + "' is a hint of intent, not a verified fact; it does not match the declared "
                    + "emergency pattern" + (p == null || p.isBlank() ? "" : " " + p) + " and no emergency flag is set, so it is "
                    + "NOT treated as a declared emergency. The change is held on authorship and timing alone.";
        }
        return "Reading of the message: no hint of urgency and no declared emergency; held on authorship and timing alone.";
    }
}
