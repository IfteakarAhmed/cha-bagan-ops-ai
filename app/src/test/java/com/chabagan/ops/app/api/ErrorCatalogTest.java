package com.chabagan.ops.app.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class ErrorCatalogTest {

    @Test
    void everyCodeHasTheStatusTheStatementGives() {
        assertThat(ErrorCode.INVALID_INPUT.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(ErrorCode.UNKNOWN_REFERENCE.status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(ErrorCode.FORBIDDEN_ROLE.status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(ErrorCode.SOURCE_UNAVAILABLE.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        EnumSet<ErrorCode> conflicts = EnumSet.of(ErrorCode.APPROVAL_MISSING, ErrorCode.INVALID_TRANSITION,
                ErrorCode.RECENT_HUMAN_CHANGE, ErrorCode.VERIFICATION_MISSING);
        conflicts.forEach(c -> assertThat(c.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(ErrorCode.values()).hasSize(8);
    }

    @Test
    void legacyCodesAreMappedAndTheOldNameIsKept() {
        ApiException unknown = new ApiException(HttpStatus.NOT_FOUND, "unknown_service", "m", java.util.Map.of("service", "s"));
        assertThat(unknown.code()).isEqualTo("UNKNOWN_REFERENCE");
        assertThat(unknown.status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(unknown.detail()).isEqualTo(java.util.Map.of("kind", "unknown_service", "service", "s"));
        assertThat(new ApiException(HttpStatus.BAD_REQUEST, "unknown_field", "m", null).code()).isEqualTo("INVALID_INPUT");
        assertThat(new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "value_mismatch", "m", null).status())
                .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(new ApiException(HttpStatus.CONFLICT, "invalid_transition", "m", null).code()).isEqualTo("INVALID_TRANSITION");
    }

    @Test
    void aStoreFailureIs503SourceUnavailableWithTheStandardBody() {
        ResponseEntity<ApiError> r = new ApiExceptionHandler().database(new DataAccessResourceFailureException("db down"));
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(r.getBody().error()).isEqualTo("SOURCE_UNAVAILABLE");
        assertThat(r.getBody().message()).contains("nothing was changed");
        assertThat(r.getBody().detail()).isNotNull();
    }
}
