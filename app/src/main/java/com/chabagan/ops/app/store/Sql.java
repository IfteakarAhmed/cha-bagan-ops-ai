package com.chabagan.ops.app.store;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/** Tiny WHERE-clause builder. Column names are fixed by the callers; values are always bound parameters. */
final class Sql {

    private final StringBuilder text;
    private final List<Object> params = new ArrayList<>();
    private boolean hasWhere;

    Sql(String base) {
        this.text = new StringBuilder(base);
    }

    Sql where(String clause, Object value) {
        text.append(hasWhere ? " AND " : " WHERE ").append(clause);
        hasWhere = true;
        params.add(value);
        return this;
    }

    Sql whereIf(Object value, String clause) {
        return value == null ? this : where(clause, value);
    }

    /** Inclusive lower bound. */
    Sql from(Instant from, String column) {
        return from == null ? this : where(column + " >= ?", OffsetDateTime.ofInstant(from, ZoneOffset.UTC));
    }

    /** Exclusive upper bound. */
    Sql to(Instant to, String column) {
        return to == null ? this : where(column + " < ?", OffsetDateTime.ofInstant(to, ZoneOffset.UTC));
    }

    Sql page(String orderBy, int limit, int offset) {
        text.append(" ORDER BY ").append(orderBy).append(" LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return this;
    }

    String sql() {
        return text.toString();
    }

    Object[] args() {
        return params.toArray();
    }
}
