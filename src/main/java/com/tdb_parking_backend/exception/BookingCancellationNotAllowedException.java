package com.tdb_parking_backend.exception;

import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.UUID;

public class BookingCancellationNotAllowedException extends ApiException {

    public BookingCancellationNotAllowedException(
            UUID bookingId,
            LocalDate windowDate,
            LocalTime startTime,
            ZoneId zoneId
    ) {
        super(
                HttpStatus.CONFLICT,
                ErrorCode.WINDOW_ALREADY_STARTED,
                "Cannot cancel booking '" + bookingId
                        + "' because its parking window started at "
                        + windowDate + " " + startTime + " (" + zoneId + ")"
        );
    }
}
