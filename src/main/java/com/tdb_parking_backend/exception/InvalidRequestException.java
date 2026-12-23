package com.tdb_parking_backend.exception;

import org.springframework.http.HttpStatus;

import java.util.List;

public class InvalidRequestException extends ApiException {

    public InvalidRequestException(String message, List<ApiFieldError> fieldErrors) {
        super(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, message, fieldErrors);
    }

    public InvalidRequestException(String message, String field, String fieldMessage) {
        this(message, List.of(new ApiFieldError(field, fieldMessage)));
    }
}
