package com.chabagan.ops.core.safety;

/** Autonomy levels of Section 20: L0 observe, L1 suggest, L2 act with approval, L3 act within guardrails. */
public enum Level {
    L0, L1, L2, L3;

    public static Level parse(String text) {
        return valueOf(text.trim().toUpperCase(java.util.Locale.ROOT));
    }

    public boolean atLeast(Level other) {
        return compareTo(other) >= 0;
    }

    public static Level max(Level a, Level b) {
        return a.compareTo(b) >= 0 ? a : b;
    }
}
