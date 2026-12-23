package com.tdb_parking_backend.service;

import com.tdb_parking_backend.exception.InvalidRequestException;
import com.tdb_parking_backend.model.ReceiptSequence;
import com.tdb_parking_backend.model.ReceiptSequenceId;
import com.tdb_parking_backend.repository.ParkingWindowRepository;
import com.tdb_parking_backend.repository.ReceiptSequenceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.Month;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class ReceiptNumberService {

    private static final Pattern GROUND_CODE_PATTERN = Pattern.compile("^[A-Z0-9]{2,10}$");
    private static final int MAX_GROUND_CODE_LENGTH = 10;

    private final ParkingWindowRepository parkingWindowRepository;
    private final ReceiptSequenceRepository receiptSequenceRepository;
    private final ReceiptSequenceBootstrapService bootstrapService;

    /**
     * Ensures the counter row for the window's parking ground and financial year exists.
     * Must be invoked outside the booking transaction so a single request never holds
     * two database connections simultaneously.
     */
    public void ensureSequenceExistsForWindow(UUID windowId, LocalDate bookingDate) {
        parkingWindowRepository.findGroundCodeById(windowId)
                .ifPresent(groundCode -> ensureSequenceExists(groundCode, bookingDate));
    }

    public void ensureSequenceExists(String groundCode, LocalDate bookingDate) {
        String financialYear = calculateFinancialYear(bookingDate);
        ReceiptSequenceId id = new ReceiptSequenceId(groundCode, financialYear);
        if (receiptSequenceRepository.existsById(id)) {
            return;
        }
        try {
            bootstrapService.insertInitialRow(groundCode, financialYear);
        } catch (DataIntegrityViolationException ignored) {
            // Another concurrent request initialized this (groundCode, financialYear) counter row.
        }
    }

    /**
     * Allocates the next gap-free receipt number inside the caller's active booking transaction
     * using a pessimistic row lock on {@code receipt_sequences}. If the booking transaction rolls
     * back, the counter increment rolls back with it.
     */
    public String allocateNextReceiptNumber(String groundCode, LocalDate bookingDate) {
        String financialYear = calculateFinancialYear(bookingDate);
        ReceiptSequence sequence = receiptSequenceRepository
                .findByKeyForUpdate(groundCode, financialYear)
                .orElseThrow(() -> new IllegalStateException(
                        "Receipt sequence row not initialized for groundCode=" + groundCode
                                + ", financialYear=" + financialYear
                ));
        long nextValue = sequence.nextSequence();
        return formatReceiptNumber(groundCode, financialYear, nextValue);
    }

    public static String calculateFinancialYear(LocalDate date) {
        int year = date.getYear();
        int startYear = date.getMonthValue() >= Month.APRIL.getValue() ? year : year - 1;
        int endYearSuffix = (startYear + 1) % 100;
        return String.format("%d-%02d", startYear, endYearSuffix);
    }

    public static String formatReceiptNumber(String groundCode, String financialYear, long sequence) {
        return String.format("%s/%s/%06d", groundCode, financialYear, sequence);
    }

    public static String resolveGroundCode(String rawGroundCode, String normalizedGroundName) {
        if (rawGroundCode != null) {
            String candidate = rawGroundCode.trim().toUpperCase(Locale.ROOT);
            if (!GROUND_CODE_PATTERN.matcher(candidate).matches()) {
                throw new InvalidRequestException(
                        "Request validation failed",
                        "groundCode",
                        "must be 2 to 10 alphanumeric characters"
                );
            }
            return candidate;
        }

        String upperName = normalizedGroundName.toUpperCase(Locale.ROOT);
        String cleaned = upperName.replaceAll("[^A-Z0-9]", "");
        if (cleaned.isEmpty()) {
            throw new InvalidRequestException(
                    "Request validation failed",
                    "groundName",
                    "must contain at least one letter or digit"
            );
        }
        if (cleaned.length() == 1) {
            return cleaned + "X";
        }
        if (cleaned.length() <= MAX_GROUND_CODE_LENGTH) {
            return cleaned;
        }
        return cleaned.substring(0, 6) + shortHash(upperName);
    }

    private static String shortHash(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().withUpperCase().formatHex(hash).substring(0, 4);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm not available", ex);
        }
    }
}
