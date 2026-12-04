package com.chabagan.ops.app.api;

import org.springframework.http.HttpStatus;

/** An error with the Section 12 body {@code {error, message, detail}}. */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final transient Object detail;

    public ApiException(HttpStatus status, String code, String message, Object detail) {
        super(message);
        this.status = status;
        this.code = code;
        this.detail = detail;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Object detail() {
        return detail;
    }
}
