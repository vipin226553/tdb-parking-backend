package com.tdb_parking_backend.exception;

import org.springframework.http.HttpStatus;

public class InsufficientCapacityException extends ApiException {

    public InsufficientCapacityException(int requestedSpaces, int remainingSpaces) {
        super(
                HttpStatus.CONFLICT,
                ErrorCode.INSUFFICIENT_CAPACITY,
                "Requested " + requestedSpaces + " space(s), but only " + remainingSpaces + " remain in this parking window"
        );
    }
}
