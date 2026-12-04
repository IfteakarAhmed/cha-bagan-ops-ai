package com.chabagan.ops.app.api;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** An error with the Section 12 body {@code {error, message, detail}}; {@code error} is an {@link ErrorCode} name. */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final ErrorCode code;
    private final transient Object detail;

    /** The canonical form: the status is the code's own. */
    public ApiException(ErrorCode code, String message, Object detail) {
        this(code, code.status(), message, detail);
    }

    /** For INVALID_INPUT that is a 422 (well formed, but contradicts the stored record). */
    public ApiException(ErrorCode code, HttpStatus status, String message, Object detail) {
        super(message);
        this.status = status;
        this.code = code;
        this.detail = detail;
    }

    /**
     * Bridge for the R1–R3 call sites, which named their errors with lowercase codes ({@code unknown_incident}).
     * The code is mapped into the catalogue and the old name is kept as {@code detail.kind}, so nothing is lost.
     */
    public ApiException(HttpStatus status, String legacyCode, String message, Object detail) {
        super(message);
        ErrorCode mapped = map(legacyCode);
        // INVALID_INPUT is 400, or 422 when the caller said so; the statement has no other 4xx for bad input.
        this.status = mapped == ErrorCode.INVALID_INPUT && status == HttpStatus.UNPROCESSABLE_ENTITY ? status : mapped.status();
        this.code = mapped;
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("kind", legacyCode);
        if (detail instanceof Map<?, ?> m) {
            m.forEach((k, v) -> d.put(String.valueOf(k), v));
        } else if (detail != null) {
            d.put("value", detail);
        }
        this.detail = d;
    }

    private static ErrorCode map(String legacy) {
        if (legacy.startsWith("unknown_") && !legacy.equals("unknown_field")) {
            return ErrorCode.UNKNOWN_REFERENCE;
        }
        return switch (legacy) {
            case "invalid_transition" -> ErrorCode.INVALID_TRANSITION;
            case "fixtures_unavailable", "store_unavailable" -> ErrorCode.SOURCE_UNAVAILABLE;
            default -> ErrorCode.INVALID_INPUT;
        };
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code.name();
    }

    public Object detail() {
        return detail;
    }
}
