package com.chabagan.ops.app.ingest;

import com.chabagan.ops.core.observe.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Chooses the {@link Clock} adapter by config: {@code ops.clock.mode} = fixture | system. */
@Configuration
public class ClockConfig {

    @Bean
    Clock clock(@Value("${ops.clock.mode}") String mode, ActiveScenario active) {
        return switch (mode.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "fixture" -> new FixtureClock(active);
            case "system" -> new SystemClock();
            default -> throw new IllegalStateException("ops.clock.mode must be 'fixture' or 'system', got '" + mode + "'");
        };
    }
}
