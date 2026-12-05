package com.chabagan.ops.core.notify;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Driven port: telling people that an incident needs them (an escalation, an approval waiting). The domain says WHAT must be
 * told and to whom (a role); an adapter decides how (pager, chat, mail, or a recording stand-in).
 *
 * <p>Contract: {@link #notify} never throws. An unreachable channel is a {@link Delivery} with {@code delivered=false} and
 * the reason, because a notification failure must never stop or undo the incident handling that caused it.
 */
public interface Notification {

    /** What to tell. {@code kind} is the event that asked for a person, {@code audience} the roles that should see it. */
    record Notice(String incidentId, String kind, List<String> audience, String subject, String body, Instant at,
            Map<String, Object> detail) {
    }

    /** What happened to it. {@code channel} names the adapter; {@code delivered} is false when nobody could be reached. */
    record Delivery(String channel, boolean delivered, String note) {
    }

    Delivery notify(Notice notice);
}
