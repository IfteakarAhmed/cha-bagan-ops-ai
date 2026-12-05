package com.chabagan.ops.app.remediation.git;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The declarative configuration file of one object, as the sandbox repositories hold it: a few header lines and a
 * {@code spec:} block with one line per field, so a change to one field is a one-line diff and a revert of that line is
 * clean. The format is deliberately strict (scripts/managed-config-ci.py reads the same lines).
 *
 * <pre>
 * repository: "infra/mesh"
 * kind: DestinationRule
 * name: ledger-service
 * spec:
 *   "trafficPolicy.connectionPool.tcp.maxConnections": 200
 * </pre>
 */
final class ConfigFile {

    /** One parsed file. {@code fields} are the spec lines, sorted by field path. */
    record Doc(String repository, String kind, String name, Map<String, String> fields) {

        String objectRef() {
            return kind + "/" + name;
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern PLAIN = Pattern.compile("^-?(0|[1-9][0-9]*)(\\.[0-9]+)?$|^(true|false)$");
    private static final Pattern SPEC_LINE = Pattern.compile("^\\s+(\"(?:[^\"\\\\]|\\\\.)*\"):\\s*(.*)$");
    private static final Pattern SAFE_WORD = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]*$");

    private ConfigFile() {
    }

    static String render(Doc d) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Declarative configuration, derived from the fixtures' change events. Edit through a pull request.\n");
        sb.append("repository: ").append(quote(d.repository() == null ? "" : d.repository())).append('\n');
        sb.append("kind: ").append(word(d.kind())).append('\n');
        sb.append("name: ").append(word(d.name())).append('\n');
        sb.append("spec:\n");
        for (Map.Entry<String, String> e : new TreeMap<>(d.fields()).entrySet()) {
            sb.append("  ").append(quote(e.getKey())).append(": ").append(scalar(e.getValue())).append('\n');
        }
        return sb.toString();
    }

    static Doc parse(String text) {
        String repository = null;
        String kind = null;
        String name = null;
        Map<String, String> fields = new TreeMap<>();
        boolean inSpec = false;
        for (String raw : text.split("\\R")) {
            if (raw.isBlank() || raw.stripLeading().startsWith("#")) {
                continue;
            }
            if (!Character.isWhitespace(raw.charAt(0))) {
                int c = raw.indexOf(':');
                String key = c < 0 ? raw.strip() : raw.substring(0, c).strip();
                String val = c < 0 ? "" : raw.substring(c + 1).strip();
                inSpec = "spec".equals(key) && val.isEmpty();
                switch (key) {
                    case "repository" -> repository = unscalar(val);
                    case "kind" -> kind = unscalar(val);
                    case "name" -> name = unscalar(val);
                    default -> { }
                }
                continue;
            }
            var m = SPEC_LINE.matcher(raw);
            if (!inSpec || !m.matches()) {
                throw new IllegalArgumentException("not a spec line: " + raw.strip());
            }
            fields.put(unscalar(m.group(1)), unscalar(m.group(2)));
        }
        if (kind == null || name == null) {
            throw new IllegalArgumentException("a configuration file needs `kind` and `name`");
        }
        return new Doc(repository, kind, name, fields);
    }

    private static String scalar(String v) {
        return PLAIN.matcher(v).matches() ? v : quote(v);
    }

    private static String word(String v) {
        return v != null && SAFE_WORD.matcher(v).matches() ? v : quote(v == null ? "" : v);
    }

    private static String quote(String v) {
        try {
            return JSON.writeValueAsString(v);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String unscalar(String v) {
        String t = v.strip();
        if (t.startsWith("\"")) {
            try {
                return JSON.readValue(t, String.class);
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException("bad quoted value: " + t);
            }
        }
        return t;
    }
}
