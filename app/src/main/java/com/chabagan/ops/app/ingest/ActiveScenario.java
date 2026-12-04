package com.chabagan.ops.app.ingest;

import com.chabagan.ops.app.store.DatasetRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

/**
 * "Now" of the most recently replayed dataset. Set by replay; on a fresh process it is recovered from the store,
 * so the fixture clock survives a restart.
 */
@Component
public class ActiveScenario {

    private final DatasetRepository datasets;
    private final AtomicReference<Instant> now = new AtomicReference<>();

    public ActiveScenario(DatasetRepository datasets) {
        this.datasets = datasets;
    }

    /** Forgets the cached replay time (after /admin/reset the datasets it came from are gone). */
    public void clear() {
        now.set(null);
    }

    public void set(Instant instant) {
        now.set(instant);
    }

    public Optional<Instant> now() {
        Instant cached = now.get();
        if (cached != null) {
            return Optional.of(cached);
        }
        Optional<Instant> stored = datasets.latestNow();
        stored.ifPresent(now::set);
        return stored;
    }
}
