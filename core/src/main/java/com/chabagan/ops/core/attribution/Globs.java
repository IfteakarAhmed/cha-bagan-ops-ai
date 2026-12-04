package com.chabagan.ops.core.attribution;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Field globs from the configuration: {@code *} matches any run of characters, everything else is literal. */
final class Globs {

    private static final Map<String, Pattern> CACHE = new ConcurrentHashMap<>();

    private Globs() {
    }

    static boolean matches(String glob, String text) {
        Pattern p = CACHE.computeIfAbsent(glob, g -> {
            StringBuilder sb = new StringBuilder();
            for (String part : g.split("\\*", -1)) {
                if (!sb.isEmpty()) {
                    sb.append(".*");
                }
                sb.append(Pattern.quote(part));
            }
            return Pattern.compile(sb.toString());
        });
        return p.matcher(text).matches();
    }
}
