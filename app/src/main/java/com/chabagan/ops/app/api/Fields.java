package com.chabagan.ops.app.api;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.Map;

/** Step one of the validation order: field presence and type. Every failure is 400 INVALID_INPUT naming the field. */
public final class Fields {

    private final JsonNode body;

    private Fields(JsonNode body) {
        this.body = body;
    }

    public static Fields of(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw invalid("The body must be a JSON object", "body", "object");
        }
        return new Fields(body);
    }

    /** A required, non-blank string. */
    public String string(String name) {
        String s = optString(name);
        if (s == null) {
            throw invalid("'" + name + "' is required", name, "non-empty string");
        }
        return s;
    }

    public String optString(String name) {
        JsonNode n = body.get(name);
        if (n == null || n.isNull()) {
            return null;
        }
        if (!n.isTextual()) {
            throw invalid("'" + name + "' must be a string", name, "string");
        }
        String s = n.asText().trim();
        return s.isEmpty() ? null : s;
    }

    public boolean bool(String name) {
        JsonNode n = body.get(name);
        if (n == null || n.isNull()) {
            throw invalid("'" + name + "' is required", name, "boolean");
        }
        if (!n.isBoolean()) {
            throw invalid("'" + name + "' must be true or false", name, "boolean");
        }
        return n.asBoolean();
    }

    /** A required number, not negative. */
    public double nonNegative(String name) {
        JsonNode n = body.get(name);
        if (n == null || n.isNull()) {
            throw invalid("'" + name + "' is required", name, "number >= 0");
        }
        if (!n.isNumber() || n.asDouble() < 0) {
            throw invalid("'" + name + "' must be a number that is not negative", name, "number >= 0");
        }
        return n.asDouble();
    }

    /** A required, non-empty array. */
    public JsonNode array(String name) {
        JsonNode n = body.get(name);
        if (n == null || n.isNull()) {
            throw invalid("'" + name + "' is required", name, "non-empty array");
        }
        if (!n.isArray() || n.isEmpty()) {
            throw invalid("'" + name + "' must be a non-empty list", name, "non-empty array");
        }
        return n;
    }

    public JsonNode optObject(String name) {
        JsonNode n = body.get(name);
        if (n == null || n.isNull()) {
            return null;
        }
        if (!n.isObject()) {
            throw invalid("'" + name + "' must be an object", name, "object");
        }
        return n;
    }

    public static ApiException invalid(String message, String field, String expected) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("field", field);
        d.put("expected", expected);
        return new ApiException(ErrorCode.INVALID_INPUT, message, d);
    }
}
