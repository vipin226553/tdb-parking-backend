package com.tdb_parking_backend.service;

import com.tdb_parking_backend.dto.BookingCreationResult;
import com.tdb_parking_backend.dto.BookingResponse;
import com.tdb_parking_backend.dto.CreateBookingRequest;
import com.tdb_parking_backend.exception.ErrorCode;
import com.tdb_parking_backend.exception.InvalidRequestException;
import com.tdb_parking_backend.exception.ResourceNotFoundException;
import com.tdb_parking_backend.model.Booking;
import com.tdb_parking_backend.model.BookingIdempotencyKey;
import com.tdb_parking_backend.model.SalesChannel;
import com.tdb_parking_backend.repository.BookingIdempotencyKeyRepository;
import com.tdb_parking_backend.repository.BookingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class BookingService {

    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
    private static final Pattern IDEMPOTENCY_KEY_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");

    private final BookingRepository bookingRepository;
    private final BookingIdempotencyKeyRepository idempotencyKeyRepository;
    private final BookingTransactionService bookingTransactionService;
    private final ReceiptNumberService receiptNumberService;
    private final Clock clock;

    public BookingResponse createBooking(UUID windowId, CreateBookingRequest request) {
        return createBookingWithIdempotency(windowId, request, null).booking();
    }

    public BookingCreationResult createBookingWithIdempotency(
            UUID windowId,
            CreateBookingRequest request,
            String rawIdempotencyKey
    ) {
        String idempotencyKey = normalizeAndValidateIdempotencyKey(rawIdempotencyKey);
        String pilgrimName = request.getPilgrimName().trim();
        String phoneNumber = request.getPhoneNumber().trim();
        List<String> normalizedVehicles = normalizeAndValidateVehicles(request.getVehicleRegistrationNumbers());
        int spacesToBook = request.getSpacesBooked() != null ? request.getSpacesBooked() : normalizedVehicles.size();

        if (spacesToBook < normalizedVehicles.size()) {
            throw new InvalidRequestException(
                    "Request validation failed",
                    "spacesBooked",
                    "must be at least the number of vehicle registration numbers (" + normalizedVehicles.size() + ")"
            );
        }

        SalesChannel salesChannel = request.getSalesChannel() != null
                ? request.getSalesChannel()
                : SalesChannel.ONLINE;

        String requestHash = idempotencyKey != null
                ? computeRequestHash(windowId, pilgrimName, phoneNumber, spacesToBook, salesChannel, normalizedVehicles)
                : null;

        // Fast-path replay lookup without acquiring the parking window row lock.
        if (idempotencyKey != null) {
            Optional<BookingIdempotencyKey> existing = idempotencyKeyRepository.findById(idempotencyKey);
            if (existing.isPresent()) {
                return bookingTransactionService.resolveReplay(existing.get(), idempotencyKey, requestHash);
            }
        }

        // Capture a single instant so sequence initialization and allocation always agree
        // on the same financial year, even across midnight on 31 March -> 1 April.
        Instant now = Instant.now(clock);
        LocalDate bookingDate = LocalDate.ofInstant(now, clock.getZone());
        receiptNumberService.ensureSequenceExistsForWindow(windowId, bookingDate);

        try {
            return bookingTransactionService.createBookingTransactional(
                    windowId,
                    pilgrimName,
                    phoneNumber,
                    spacesToBook,
                    normalizedVehicles,
                    salesChannel,
                    idempotencyKey,
                    requestHash,
                    now
            );
        } catch (DataIntegrityViolationException ex) {
            // Handles concurrent requests carrying the same Idempotency-Key across different windows.
            if (idempotencyKey != null) {
                Optional<BookingIdempotencyKey> existing = idempotencyKeyRepository.findById(idempotencyKey);
                if (existing.isPresent()) {
                    return bookingTransactionService.resolveReplay(existing.get(), idempotencyKey, requestHash);
                }
            }
            throw ex;
        }
    }

    @Transactional(readOnly = true)
    public BookingResponse getBooking(UUID bookingId) {
        Booking booking = bookingRepository.findByIdWithDetails(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        ErrorCode.BOOKING_NOT_FOUND,
                        "Booking not found with id: " + bookingId
                ));
        return BookingResponse.from(booking);
    }

    /**
     * Cancels a booking and returns its spaces to the parking window.
     * <p>
     * Cancellation is rejected once the parking window has started. Repeating
     * cancellation for an already-cancelled booking is idempotent: it returns
     * the existing cancelled booking state without releasing spaces a second time
     * or modifying {@code cancelledAt}.
     */
    public BookingResponse cancelBooking(UUID bookingId) {
        return bookingTransactionService.cancelBookingTransactional(bookingId);
    }

    private String normalizeAndValidateIdempotencyKey(String rawKey) {
        if (rawKey == null) {
            return null;
        }
        String trimmed = rawKey.trim();
        if (!IDEMPOTENCY_KEY_PATTERN.matcher(trimmed).matches()) {
            throw new InvalidRequestException(
                    "Request validation failed",
                    IDEMPOTENCY_KEY_HEADER,
                    "must be 1 to 128 characters containing letters, digits, dots, underscores, colons, or hyphens"
            );
        }
        return trimmed;
    }

    private List<String> normalizeAndValidateVehicles(List<String> rawVehicles) {
        List<String> normalized = new ArrayList<>(rawVehicles.size());
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < rawVehicles.size(); i++) {
            String value = rawVehicles.get(i).trim().toUpperCase(Locale.ROOT);
            if (value.length() < 4 || value.length() > 20) {
                throw new InvalidRequestException(
                        "Request validation failed",
                        "vehicleRegistrationNumbers[" + i + "]",
                        "must be between 4 and 20 characters after trimming"
                );
            }
            if (!seen.add(value)) {
                throw new InvalidRequestException(
                        "Request validation failed",
                        "vehicleRegistrationNumbers[" + i + "]",
                        "duplicate vehicle registration number '" + value + "'"
                );
            }
            normalized.add(value);
        }
        return normalized;
    }

    private String computeRequestHash(
            UUID windowId,
            String pilgrimName,
            String phoneNumber,
            int spacesToBook,
            SalesChannel salesChannel,
            List<String> normalizedVehicles
    ) {
        List<String> sortedVehicles = new ArrayList<>(normalizedVehicles);
        sortedVehicles.sort(Comparator.naturalOrder());

        MessageDigest digest = newSha256();
        updateLengthPrefixedField(digest, windowId.toString());
        updateLengthPrefixedField(digest, pilgrimName);
        updateLengthPrefixedField(digest, phoneNumber);
        updateLengthPrefixedField(digest, String.valueOf(spacesToBook));
        updateLengthPrefixedField(digest, salesChannel.name());
        updateLengthPrefixedField(digest, String.valueOf(sortedVehicles.size()));
        for (String vehicle : sortedVehicles) {
            updateLengthPrefixedField(digest, vehicle);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm not available", ex);
        }
    }

    private static void updateLengthPrefixedField(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }
}
