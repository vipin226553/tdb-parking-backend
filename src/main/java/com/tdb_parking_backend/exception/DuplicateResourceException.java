package com.tdb_parking_backend.exception;

import org.springframework.http.HttpStatus;

public class DuplicateResourceException extends ApiException {

    public DuplicateResourceException(ErrorCode code, String message) {
        super(HttpStatus.CONFLICT, code, message);
    }
}
