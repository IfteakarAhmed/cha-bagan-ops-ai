package com.chabagan.ops.app.store;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** JDBC value helpers shared by the writer and the readers. */
final class Rows {

    private Rows() {
    }

    static void ts(PreparedStatement ps, int i, Instant t) throws SQLException {
        if (t == null) {
            ps.setNull(i, Types.TIMESTAMP_WITH_TIMEZONE);
        } else {
            ps.setObject(i, OffsetDateTime.ofInstant(t, ZoneOffset.UTC));
        }
    }

    static void text(PreparedStatement ps, int i, String s) throws SQLException {
        if (s == null) {
            ps.setNull(i, Types.VARCHAR);
        } else {
            ps.setString(i, s);
        }
    }

    static void flags(PreparedStatement ps, int i, Set<String> flags) throws SQLException {
        ps.setArray(i, ps.getConnection().createArrayOf("text", flags.toArray()));
    }

    static void json(ObjectMapper m, PreparedStatement ps, int i, Object value) throws SQLException {
        try {
            ps.setString(i, m.writeValueAsString(value));
        } catch (JsonProcessingException e) {
            throw new SQLException("cannot serialise JSON column", e);
        }
    }

    static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime o = rs.getObject(col, OffsetDateTime.class);
        return o == null ? null : o.toInstant();
    }

    static Set<String> flags(ResultSet rs, String col) throws SQLException {
        Array a = rs.getArray(col);
        Set<String> out = new TreeSet<>();
        if (a != null) {
            for (Object o : (Object[]) a.getArray()) {
                out.add((String) o);
            }
        }
        return out;
    }

    static List<String> stringList(ResultSet rs, String col) throws SQLException {
        Array a = rs.getArray(col);
        List<String> out = new ArrayList<>();
        if (a != null) {
            for (Object o : (Object[]) a.getArray()) {
                out.add((String) o);
            }
        }
        return out;
    }

    static Map<String, Object> map(ObjectMapper m, ResultSet rs, String col) throws SQLException {
        String s = rs.getString(col);
        if (s == null) {
            return new LinkedHashMap<>();
        }
        try {
            return m.readValue(s, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (JsonProcessingException e) {
            throw new SQLException("bad JSON in column " + col, e);
        }
    }

    static Map<String, String> stringMap(ObjectMapper m, ResultSet rs, String col) throws SQLException {
        Map<String, String> out = new LinkedHashMap<>();
        map(m, rs, col).forEach((k, v) -> out.put(k, String.valueOf(v)));
        return out;
    }

    static Map<String, Integer> intMap(ObjectMapper m, ResultSet rs, String col) throws SQLException {
        Map<String, Integer> out = new LinkedHashMap<>();
        map(m, rs, col).forEach((k, v) -> out.put(k, ((Number) v).intValue()));
        return out;
    }
}
