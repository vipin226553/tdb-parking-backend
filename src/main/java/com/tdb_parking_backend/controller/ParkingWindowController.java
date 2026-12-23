package com.tdb_parking_backend.controller;

import com.tdb_parking_backend.dto.BookingResponse;
import com.tdb_parking_backend.dto.CreateBookingRequest;
import com.tdb_parking_backend.dto.CreateParkingWindowRequest;
import com.tdb_parking_backend.dto.ParkingWindowResponse;
import com.tdb_parking_backend.service.BookingService;
import com.tdb_parking_backend.service.ParkingWindowService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/parking-windows")
@RequiredArgsConstructor
public class ParkingWindowController {

    private final ParkingWindowService parkingWindowService;
    private final BookingService bookingService;

    @PostMapping
    public ResponseEntity<ParkingWindowResponse> createWindow(
            @Valid @RequestBody CreateParkingWindowRequest request
    ) {
        ParkingWindowResponse response = parkingWindowService.createWindow(request);

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/{windowId}")
    public ResponseEntity<ParkingWindowResponse> getWindow(@PathVariable UUID windowId) {
        return ResponseEntity.ok(parkingWindowService.getWindow(windowId));
    }

    @PostMapping("/{windowId}/bookings")
    public ResponseEntity<BookingResponse> createBooking(
            @PathVariable UUID windowId,
            @Valid @RequestBody CreateBookingRequest request
    ) {
        BookingResponse response =
                bookingService.createBooking(windowId, request);

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}
