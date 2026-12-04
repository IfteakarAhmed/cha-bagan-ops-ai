package com.chabagan.ops.app.store;

/** Who did it, for the history event. There is no authentication yet: the headers are taken as stated. */
public record Actor(String actor, String role) {

    public static final Actor SYSTEM = new Actor("system", "platform");

    /** Blank or missing headers fall back to system/platform. */
    public static Actor of(String actor, String role) {
        return new Actor(actor == null || actor.isBlank() ? SYSTEM.actor() : actor.trim(),
                role == null || role.isBlank() ? SYSTEM.role() : role.trim());
    }
}
