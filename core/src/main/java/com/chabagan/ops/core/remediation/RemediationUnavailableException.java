package com.chabagan.ops.core.remediation;

/** The cluster could not be reached. Nothing was changed; trying again later is safe (the key makes it idempotent). */
public class RemediationUnavailableException extends RuntimeException {

    public RemediationUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
