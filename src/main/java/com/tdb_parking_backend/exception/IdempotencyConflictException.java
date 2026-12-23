package com.tdb_parking_backend.exception;

import org.springframework.http.HttpStatus;

public class IdempotencyConflictException extends ApiException {

    public IdempotencyConflictException(String idempotencyKey) {
        super(
                HttpStatus.UNPROCESSABLE_ENTITY,
                ErrorCode.IDEMPOTENCY_KEY_REUSED,
                "Idempotency-Key '" + idempotencyKey + "' was already used with a different booking request"
        );
    }
}
