package com.chabagan.ops.app.notify;

import com.chabagan.ops.core.notify.Notification;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * SIMULATED {@link Notification} adapter. Nothing leaves this process: no pager, mail, chat or SMS is contacted. It keeps the
 * last notices in memory (per process; not shared between API instances and gone on restart) and writes one log line, so a
 * demo and a test can see that a person would have been told. The durable record of the same fact is the history event
 * ({@code incident_escalated}, {@code approval_requested}); this adapter is only the "tell someone" seam.
 */
@Component
public class RecordingNotification implements Notification {

    public static final String CHANNEL = "recording (simulated: nothing is sent)";
    private static final int KEEP = 200;
    private static final Logger LOG = LoggerFactory.getLogger(RecordingNotification.class);

    /** One recorded notice and what became of it. */
    public record Sent(Notice notice, Delivery delivery) {
    }

    private final Deque<Sent> sent = new ArrayDeque<>();

    @Override
    public synchronized Delivery notify(Notice notice) {
        Delivery d = new Delivery(CHANNEL, true, "recorded in memory; no external channel was contacted");
        sent.addFirst(new Sent(notice, d));
        while (sent.size() > KEEP) {
            sent.removeLast();
        }
        LOG.info("notify [{}] {} -> {}: {}", notice.kind(), notice.incidentId(), notice.audience(), notice.subject());
        return d;
    }

    /** Newest first; all incidents when {@code incidentId} is null. */
    public synchronized List<Sent> recent(String incidentId) {
        List<Sent> out = new ArrayList<>();
        for (Sent s : sent) {
            if (incidentId == null || incidentId.equals(s.notice().incidentId())) {
                out.add(s);
            }
        }
        return out;
    }

    /** Tests: forget everything. */
    public synchronized void clear() {
        sent.clear();
    }
}
