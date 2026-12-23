package com.tdb_parking_backend.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tdb_parking_backend.dto.BookingCreationResult;
import com.tdb_parking_backend.dto.BookingResponse;
import com.tdb_parking_backend.exception.ErrorCode;
import com.tdb_parking_backend.exception.IdempotencyConflictException;
import com.tdb_parking_backend.exception.InsufficientCapacityException;
import com.tdb_parking_backend.exception.ResourceNotFoundException;
import com.tdb_parking_backend.model.Booking;
import com.tdb_parking_backend.model.BookingIdempotencyKey;
import com.tdb_parking_backend.model.ParkingWindow;
import com.tdb_parking_backend.model.SalesChannel;
import com.tdb_parking_backend.repository.BookingIdempotencyKeyRepository;
import com.tdb_parking_backend.repository.BookingRepository;
import com.tdb_parking_backend.repository.ParkingWindowRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class BookingTransactionService {

    private final ParkingWindowRepository parkingWindowRepository;
    private final BookingRepository bookingRepository;
    private final BookingIdempotencyKeyRepository idempotencyKeyRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Transactional
    public BookingCreationResult createBookingTransactional(
            UUID windowId,
            String pilgrimName,
            String phoneNumber,
            int spacesToBook,
            List<String> normalizedVehicles,
            SalesChannel salesChannel,
            String idempotencyKey,
            String requestHash
    ) {
        ParkingWindow window = parkingWindowRepository.findByIdForUpdate(windowId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        ErrorCode.WINDOW_NOT_FOUND,
                        "Parking window not found with id: " + windowId
                ));

        // Double-check after acquiring the row lock so concurrent retries on the same
        // window see the committed booking and return the exact original result.
        if (idempotencyKey != null) {
            Optional<BookingIdempotencyKey> existing = idempotencyKeyRepository.findById(idempotencyKey);
            if (existing.isPresent()) {
                return resolveReplay(existing.get(), idempotencyKey, requestHash);
            }
        }

        int remaining = window.getRemainingSpaces();
        if (spacesToBook > remaining) {
            throw new InsufficientCapacityException(spacesToBook, remaining);
        }

        Instant now = Instant.now(clock);
        window.reserveSpaces(spacesToBook, now);

        Booking booking = Booking.builder()
                .parkingWindow(window)
                .pilgrimName(pilgrimName)
                .phoneNumber(phoneNumber)
                .spacesBooked(spacesToBook)
                .salesChannel(salesChannel)
                .createdAt(now)
                .build();
        for (String registrationNumber : normalizedVehicles) {
            booking.addVehicle(registrationNumber);
        }

        Booking saved = bookingRepository.save(booking);
        BookingResponse response = BookingResponse.from(saved);
        int statusCode = HttpStatus.CREATED.value();

        if (idempotencyKey != null) {
            BookingIdempotencyKey record = BookingIdempotencyKey.builder()
                    .idempotencyKey(idempotencyKey)
                    .windowId(windowId)
                    .booking(saved)
                    .requestHash(requestHash)
                    .responseStatus(statusCode)
                    .responseBody(serializeResponse(response))
                    .createdAt(now)
                    .build();
            idempotencyKeyRepository.saveAndFlush(record);
        }

        return new BookingCreationResult(response, statusCode, false);
    }

    public BookingCreationResult resolveReplay(
            BookingIdempotencyKey record,
            String idempotencyKey,
            String requestHash
    ) {
        if (!record.getRequestHash().equals(requestHash)) {
            throw new IdempotencyConflictException(idempotencyKey);
        }
        return new BookingCreationResult(
                deserializeResponse(record.getResponseBody()),
                record.getResponseStatus(),
                true
        );
    }

    private String serializeResponse(BookingResponse response) {
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize booking response for idempotency record", ex);
        }
    }

    private BookingResponse deserializeResponse(String responseBody) {
        try {
            return objectMapper.readValue(responseBody, BookingResponse.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize stored idempotent booking response", ex);
        }
    }
}
