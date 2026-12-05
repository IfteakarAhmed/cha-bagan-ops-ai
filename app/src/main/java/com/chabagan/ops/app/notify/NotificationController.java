package com.chabagan.ops.app.notify;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read-only view of what the simulated notifier recorded in THIS process. */
@RestController
public class NotificationController {

    private final RecordingNotification notifier;

    public NotificationController(RecordingNotification notifier) {
        this.notifier = notifier;
    }

    @GetMapping("/notifications")
    public Map<String, Object> list(@RequestParam(name = "incident_id", required = false) String incidentId) {
        List<Map<String, Object>> items = notifier.recent(incidentId).stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("incident_id", s.notice().incidentId());
            m.put("kind", s.notice().kind());
            m.put("audience", s.notice().audience());
            m.put("subject", s.notice().subject());
            m.put("body", s.notice().body());
            m.put("at", s.notice().at());
            m.put("detail", s.notice().detail());
            m.put("delivery", Map.of("channel", s.delivery().channel(), "delivered", s.delivery().delivered(),
                    "note", s.delivery().note()));
            return m;
        }).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("label", "simulated: notices are recorded in this process only; nothing is sent to a person");
        out.put("items", items);
        return out;
    }
}
