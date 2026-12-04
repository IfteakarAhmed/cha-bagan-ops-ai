package com.chabagan.ops.core.observe;

import java.time.Instant;

/** The only source of "now". In replay it is the fixture's decision time, never the wall clock. */
public interface Clock {
    Instant now();
}
