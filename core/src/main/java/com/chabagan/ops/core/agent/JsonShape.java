package com.chabagan.ops.core.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A small JSON-schema checker for model output, over already-parsed values (Map, List, String, Number, Boolean).
 * Supports exactly what the advisory schemas use: {@code type} (object, array, string, boolean, number),
 * {@code properties}, {@code required}, {@code additionalProperties: false}, {@code enum}, {@code items},
 * {@code maxItems}, {@code minLength}, {@code maxLength}. The same schema map is sent to the model in the prompt and
 * used here, so what the model is told and what is enforced cannot drift apart. No library: core stays pure.
 */
public final class JsonShape {

    private JsonShape() {
    }

    /** Every violation of {@code schema} by {@code value}; empty means it conforms. */
    public static List<String> violations(Object value, Map<String, Object> schema) {
        List<String> out = new ArrayList<>();
        check(value, schema, "$", out);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void check(Object v, Map<String, Object> s, String at, List<String> out) {
        Object type = s.get("type");
        if (type != null && !typeMatches(v, String.valueOf(type))) {
            out.add(at + " must be " + type + (v == null ? " (is missing or null)" : ""));
            return;
        }
        if (s.get("enum") instanceof List<?> allowed && !allowed.contains(v)) {
            out.add(at + " must be one of " + allowed + " (got " + v + ")");
        }
        if (v instanceof String str) {
            if (s.get("minLength") instanceof Number n && str.strip().length() < n.intValue()) {
                out.add(at + " must not be empty");
            }
            if (s.get("maxLength") instanceof Number n && str.length() > n.intValue()) {
                out.add(at + " is longer than " + n.intValue() + " characters");
            }
        }
        if (v instanceof List<?> list) {
            if (s.get("maxItems") instanceof Number n && list.size() > n.intValue()) {
                out.add(at + " has more than " + n.intValue() + " items");
            }
            if (s.get("items") instanceof Map<?, ?> item) {
                for (int i = 0; i < list.size(); i++) {
                    check(list.get(i), (Map<String, Object>) item, at + "[" + i + "]", out);
                }
            }
        }
        if (v instanceof Map<?, ?> obj) {
            Map<String, Object> props = s.get("properties") instanceof Map<?, ?> p ? (Map<String, Object>) p : Map.of();
            if (s.get("required") instanceof List<?> req) {
                for (Object r : req) {
                    if (obj.get(r) == null) {
                        out.add(at + "." + r + " is required");
                    }
                }
            }
            for (Map.Entry<?, ?> e : obj.entrySet()) {
                Object sub = props.get(String.valueOf(e.getKey()));
                if (sub instanceof Map<?, ?> m) {
                    check(e.getValue(), (Map<String, Object>) m, at + "." + e.getKey(), out);
                } else if (Boolean.FALSE.equals(s.get("additionalProperties"))) {
                    out.add(at + "." + e.getKey() + " is not allowed");
                }
            }
        }
    }

    private static boolean typeMatches(Object v, String type) {
        return switch (type) {
            case "object" -> v instanceof Map;
            case "array" -> v instanceof List;
            case "string" -> v instanceof String;
            case "boolean" -> v instanceof Boolean;
            case "number" -> v instanceof Number;
            default -> true;
        };
    }
}
