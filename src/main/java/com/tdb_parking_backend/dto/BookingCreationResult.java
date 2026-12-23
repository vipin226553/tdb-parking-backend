package com.tdb_parking_backend.dto;

public record BookingCreationResult(
        BookingResponse booking,
        int statusCode,
        boolean replayed
) {
}
