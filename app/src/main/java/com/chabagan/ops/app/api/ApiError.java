package com.chabagan.ops.app.api;

/** Error body, Section 12. */
public record ApiError(String error, String message, Object detail) {
}
