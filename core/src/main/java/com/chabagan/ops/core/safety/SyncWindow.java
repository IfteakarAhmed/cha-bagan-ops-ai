package com.chabagan.ops.core.safety;

import java.util.List;

/** A sync window of a GitOps controller: {@code deny} blocks syncs while it is open, {@code allow} only permits them then. */
public record SyncWindow(String controller, String kind, String schedule, String duration, List<String> applications,
        boolean manualSync, String timezone, Boolean activeAtEnd) {

    public boolean appliesTo(Controller c) {
        boolean byController = controller == null || controller.isBlank() || controller.equals(c.name());
        boolean byApp = applications == null || applications.isEmpty() || applications.contains(c.app());
        return byController && byApp;
    }

    public boolean deny() {
        return "deny".equalsIgnoreCase(kind);
    }
}
