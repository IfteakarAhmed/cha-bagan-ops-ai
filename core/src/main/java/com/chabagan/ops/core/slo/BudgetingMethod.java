package com.chabagan.ops.core.slo;

import java.util.Locale;

/** How the error budget is counted (Part II, R8). Only {@code OCCURRENCES} is implemented. */
public enum BudgetingMethod {
    OCCURRENCES, TIMESLICES;

    public static BudgetingMethod parse(String text) {
        try {
            return valueOf(text.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("budgeting_method must be 'occurrences' or 'timeslices', got '" + text + "'");
        }
    }

    public String text() {
        return name().toLowerCase(Locale.ROOT);
    }
}
