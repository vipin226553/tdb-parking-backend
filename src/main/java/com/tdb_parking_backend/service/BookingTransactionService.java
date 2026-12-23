package com.tdb_parking_backend.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tdb_parking_backend.dto.BookingCreationResult;
import com.tdb_parking_backend.dto.BookingResponse;
import com.tdb_parking_backend.exception.BookingCancellationNotAllowedException;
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
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class BookingTransactionService {

    private final ParkingWindowRepository parkingWindowRepository;
    private final BookingRepository bookingRepository;
    private final BookingIdempotencyKeyRepository idempotencyKeyRepository;
    private final ReceiptNumberService receiptNumberService;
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
            String requestHash,
            Instant now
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

        window.reserveSpaces(spacesToBook, now);
        LocalDate bookingDate = LocalDate.ofInstant(now, clock.getZone());
        String receiptNumber = receiptNumberService.allocateNextReceiptNumber(window.getGroundCode(), bookingDate);

        Booking booking = Booking.builder()
                .parkingWindow(window)
                .receiptNumber(receiptNumber)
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

    @Transactional
    public BookingResponse cancelBookingTransactional(UUID bookingId) {
        UUID windowId = bookingRepository.findWindowIdById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        ErrorCode.BOOKING_NOT_FOUND,
                        "Booking not found with id: " + bookingId
                ));

        // Acquire the parking window row lock first (same order as booking creation)
        // to avoid deadlocks and serialize concurrent booking/cancellation updates.
        ParkingWindow window = parkingWindowRepository.findByIdForUpdate(windowId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        ErrorCode.WINDOW_NOT_FOUND,
                        "Parking window not found with id: " + windowId
                ));

        Booking booking = bookingRepository.findByIdWithDetails(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        ErrorCode.BOOKING_NOT_FOUND,
                        "Booking not found with id: " + bookingId
                ));

        // Idempotent cancellation: repeating cancel on an already-cancelled booking
        // returns 200 OK with the existing cancelled state without releasing spaces again.
        if (booking.isCancelled()) {
            return BookingResponse.from(booking);
        }

        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        if (window.hasStarted(now, clock.getZone())) {
            throw new BookingCancellationNotAllowedException(
                    bookingId,
                    window.getWindowDate(),
                    window.getStartTime(),
                    clock.getZone()
            );
        }

        window.releaseSpaces(booking.getSpacesBooked(), now);
        booking.cancel(now);

        return BookingResponse.from(booking);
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
