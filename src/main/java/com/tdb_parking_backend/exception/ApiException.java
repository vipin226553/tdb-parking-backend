package com.tdb_parking_backend.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

import java.util.List;

@Getter
public abstract class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final ErrorCode code;
    private final List<ApiFieldError> fieldErrors;

    protected ApiException(HttpStatus status, ErrorCode code, String message) {
        this(status, code, message, List.of());
    }

    protected ApiException(HttpStatus status, ErrorCode code, String message, List<ApiFieldError> fieldErrors) {
        super(message);
        this.status = status;
        this.code = code;
        this.fieldErrors = fieldErrors == null ? List.of() : List.copyOf(fieldErrors);
    }
}
