package com.chabagan.ops.core.safety;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Shared reading of the GitOps facts: which self-healing controllers own the target, and are syncs blocked now. */
public final class GitOpsView {

    /** A sync window that stops the controller syncing at this moment. */
    public record Block(SyncWindow window, CronWindow.Open open, String why) {
    }

    private GitOpsView() {
    }

    /** Self-healing controllers that watch a change the action would alter, when the action goes straight to the cluster. */
    public static List<Controller> owners(GateContext c) {
        List<Controller> out = new ArrayList<>();
        if (!c.action().rung().changesTarget() || !"cluster".equals(c.action().rung().appliesVia())) {
            return out;
        }
        for (Controller k : c.controllers()) {
            if (k.selfHeal() && c.changes().stream().anyMatch(k::owns)) {
                out.add(k);
            }
        }
        return out;
    }

    /** The window that blocks this controller's syncs now, if any. A deny window that is open blocks; with allow windows, none open blocks. */
    public static Optional<Block> blockedNow(Controller k, List<SyncWindow> windows, Instant now) {
        boolean sawAllow = false;
        for (SyncWindow w : windows) {
            if (!w.appliesTo(k)) {
                continue;
            }
            Optional<CronWindow.Open> open = CronWindow.openAt(w, now);
            if (w.deny() && open.isPresent()) {
                return Optional.of(new Block(w, open.get(), "deny window open"));
            }
            if (!w.deny()) {
                sawAllow = true;
                if (open.isPresent()) {
                    return Optional.empty();
                }
            }
        }
        if (sawAllow) {
            return Optional.of(new Block(null, null, "no allow window is open"));
        }
        return Optional.empty();
    }

    /** "04:00 +06:00" in the window's own zone, else +06:00 (display zone). */
    public static String local(Instant t, SyncWindow w) {
        ZoneId zone = ZoneOffset.ofHours(6);
        if (w != null && w.timezone() != null && !w.timezone().isBlank()) {
            try {
                zone = ZoneId.of(w.timezone());
            } catch (RuntimeException ignored) {
                // keep the display zone
            }
        }
        return DateTimeFormatter.ofPattern("HH:mm xxx").format(t.atZone(zone));
    }
}
