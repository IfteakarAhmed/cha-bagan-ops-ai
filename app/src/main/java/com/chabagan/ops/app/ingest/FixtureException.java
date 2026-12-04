package com.chabagan.ops.app.ingest;

/** A fixture file that cannot be turned into records. Nothing is stored for it. */
public class FixtureException extends RuntimeException {
    public FixtureException(String message) {
        super(message);
    }
}
