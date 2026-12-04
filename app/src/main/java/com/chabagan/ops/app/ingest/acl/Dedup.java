package com.chabagan.ops.app.ingest.acl;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Same entity + same window + same underlying event = one observation. Identity is the natural key the caller
 * supplies, never value equality: two entities with identical values stay separate observations. The first
 * occurrence is kept unchanged; later ones are dropped and counted.
 */
public final class Dedup {

    public record Result<T>(List<T> kept, int dropped) {
    }

    private Dedup() {
    }

    public static <T> Result<T> unique(List<T> items, Function<T, String> naturalKey) {
        Set<String> seen = new HashSet<>();
        List<T> kept = new ArrayList<>(items.size());
        for (T item : items) {
            if (seen.add(naturalKey.apply(item))) {
                kept.add(item);
            }
        }
        return new Result<>(kept, items.size() - kept.size());
    }
}
