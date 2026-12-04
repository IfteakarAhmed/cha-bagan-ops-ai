package com.chabagan.ops.app.ingest.acl;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Anti-corruption for attribute names: old and new spellings of the same attribute become the stable
 * OpenTelemetry name. If both spellings are present the stable one wins.
 */
public final class AttributeAliases {

    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("http.status_code", "http.response.status_code"),
            Map.entry("http.method", "http.request.method"),
            Map.entry("http.url", "url.full"),
            Map.entry("http.scheme", "url.scheme"),
            Map.entry("http.target", "url.path"),
            Map.entry("http.user_agent", "user_agent.original"),
            Map.entry("net.peer.name", "server.address"),
            Map.entry("net.peer.port", "server.port"),
            Map.entry("Service_Name", "service.name"),
            Map.entry("service_name", "service.name"),
            Map.entry("ServiceName", "service.name"));

    private AttributeAliases() {
    }

    public static String canonical(String name) {
        return ALIASES.getOrDefault(name, name);
    }

    /** Renames aliased keys, keeping insertion order. A legacy key is dropped when its stable twin is present. */
    public static Map<String, Object> normalise(Map<String, Object> raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        raw.forEach((k, v) -> {
            String c = canonical(k);
            if (c.equals(k) || !raw.containsKey(c)) {
                out.putIfAbsent(c, v);
            }
        });
        return out;
    }
}
