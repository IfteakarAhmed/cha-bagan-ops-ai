package com.chabagan.ops.core.slo;

import java.util.Locale;

/**
 * What a window longer than the data is assumed to contain. A fixture holds 5 minutes; the ladder needs 1 h to 3 d.
 * {@code EXTRAPOLATE}: the observed rate held over the whole long window (Part I, Appendix C).
 * {@code CLEAN_PRIOR}: everything before the data was clean at the same request rate (Section 17, erratum 5).
 */
public enum LongWindowAssumption {
    EXTRAPOLATE("the observed error rate is held over the whole window"),
    CLEAN_PRIOR("the time before the data was clean, at the same request rate");

    private final String meaning;

    LongWindowAssumption(String meaning) {
        this.meaning = meaning;
    }

    public String meaning() {
        return meaning;
    }

    public String text() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static LongWindowAssumption parse(String text) {
        try {
            return valueOf(text.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("long_window_assumption must be 'extrapolate' or 'clean_prior', got '" + text + "'");
        }
    }
}
