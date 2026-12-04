package com.chabagan.ops.core.safety;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class CronWindowTest {

    private static SyncWindow window(String schedule, String duration, String zone, Boolean flag) {
        return new SyncWindow("c", "deny", schedule, duration, List.of(), false, zone, flag);
    }

    @Test
    void aDailyWindowIsOpenInsideItsDurationInItsOwnTimeZone() {
        SyncWindow w = window("0 1 * * *", "3h", "Asia/Dhaka", null);
        var open = CronWindow.openAt(w, Instant.parse("2030-01-01T02:05:00+06:00")).orElseThrow();
        assertThat(open.start()).isEqualTo(Instant.parse("2030-01-01T01:00:00+06:00"));
        assertThat(open.end()).isEqualTo(Instant.parse("2030-01-01T04:00:00+06:00"));
        assertThat(CronWindow.openAt(w, Instant.parse("2030-01-01T04:00:00+06:00"))).isEmpty();      // end is exclusive
        assertThat(CronWindow.openAt(w, Instant.parse("2030-01-01T00:59:00+06:00"))).isEmpty();
        assertThat(CronWindow.openAt(w, Instant.parse("2030-01-01T01:00:00+06:00"))).isPresent();
    }

    @Test
    void listsRangesAndStepsAreUnderstood() {
        SyncWindow w = window("*/30 9-17 * * 1-5", "10m", "UTC", null);
        assertThat(CronWindow.openAt(w, Instant.parse("2030-01-02T09:35:00Z"))).isPresent();        // a Wednesday
        assertThat(CronWindow.openAt(w, Instant.parse("2030-01-02T09:45:00Z"))).isEmpty();
        assertThat(CronWindow.openAt(w, Instant.parse("2030-01-05T09:05:00Z"))).isEmpty();          // a Saturday
    }

    @Test
    void anUnreadableScheduleFallsBackToTheFlagTheDataCarries() {
        assertThat(CronWindow.openAt(window("not a cron", "3h", "UTC", true), Instant.now()).orElseThrow().fromFlag()).isTrue();
        assertThat(CronWindow.openAt(window("not a cron", "3h", "UTC", null), Instant.now())).isEmpty();
    }
}
