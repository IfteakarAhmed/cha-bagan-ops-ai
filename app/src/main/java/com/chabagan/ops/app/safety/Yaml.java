package com.chabagan.ops.app.safety;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Small helpers for reading config YAML into plain values. Bad values fail with the key that is wrong. */
final class Yaml {

    private Yaml() {
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> read(Path file) throws IOException {
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Object parsed = new org.yaml.snakeyaml.Yaml(new SafeConstructor(new LoaderOptions())).load(r);
            if (parsed == null) {
                return new LinkedHashMap<>();
            }
            if (!(parsed instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException(file + ": top level must be a mapping");
            }
            return (Map<String, Object>) m;
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o, String key) {
        if (o == null) {
            return new LinkedHashMap<>();
        }
        if (!(o instanceof Map<?, ?>)) {
            throw new IllegalArgumentException(key + " must be a mapping");
        }
        return (Map<String, Object>) o;
    }

    static List<Object> list(Object o, String key) {
        if (o == null) {
            return new ArrayList<>();
        }
        if (!(o instanceof List<?> l)) {
            throw new IllegalArgumentException(key + " must be a list");
        }
        return new ArrayList<>(l);
    }

    static String str(Object o) {
        return o == null ? null : o.toString();
    }

    static String req(Map<String, Object> m, String key, String where) {
        String s = str(m.get(key));
        if (s == null || s.isBlank()) {
            throw new IllegalArgumentException(where + "." + key + " is required");
        }
        return s;
    }

    static List<String> strings(Object o, String key) {
        List<String> out = new ArrayList<>();
        for (Object x : list(o, key)) {
            out.add(String.valueOf(x));
        }
        return out;
    }

    static int integer(Object o, int dflt, String key) {
        if (o == null) {
            return dflt;
        }
        if (o instanceof Number n) {
            return n.intValue();
        }
        throw new IllegalArgumentException(key + " must be a number");
    }

    static boolean bool(Object o, boolean dflt) {
        return o == null ? dflt : Boolean.parseBoolean(o.toString());
    }
}
