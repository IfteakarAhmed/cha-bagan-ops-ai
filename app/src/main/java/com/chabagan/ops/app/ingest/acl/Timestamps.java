package com.chabagan.ops.app.ingest.acl;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

/**
 * Anti-corruption for time: every timestamp that enters the platform becomes a UTC {@link Instant}.
 * An offset-aware timestamp is unambiguous. One without an offset is ambiguous: it is read as UTC only so the
 * record can be stored, and the result says so, so the caller flags the record.
 */
public final class Timestamps {

    public static final String AMBIGUOUS_FLAG = "timestamp_ambiguous";

    /** @param ambiguous true when the text carried no UTC offset */
    public record Parsed(Instant instant, boolean ambiguous) {
    }

    private Timestamps() {
    }

    /** Parses ISO-8601 with an offset or {@code Z}; without an offset the result is ambiguous. Null if unparseable. */
    public static Parsed parse(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String t = text.trim();
        try {
            return new Parsed(OffsetDateTime.parse(t).toInstant(), false);
        } catch (DateTimeParseException ignored) {
            // fall through to the offset-less form
        }
        try {
            return new Parsed(LocalDateTime.parse(t).toInstant(java.time.ZoneOffset.UTC), true);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    /** OTLP {@code *TimeUnixNano}: a decimal string (or number) of nanoseconds since the epoch. Null if unparseable. */
    public static Instant fromUnixNano(String nanos) {
        if (nanos == null || nanos.isBlank()) {
            return null;
        }
        try {
            long n = Long.parseLong(nanos.trim());
            return Instant.ofEpochSecond(Math.floorDiv(n, 1_000_000_000L), Math.floorMod(n, 1_000_000_000L));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
