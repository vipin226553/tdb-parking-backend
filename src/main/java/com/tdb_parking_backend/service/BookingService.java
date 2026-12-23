package com.tdb_parking_backend.service;

import com.tdb_parking_backend.model.Booking;
import com.tdb_parking_backend.model.ParkingWindow;
import com.tdb_parking_backend.model.SalesChannel;
import com.tdb_parking_backend.dto.BookingResponse;
import com.tdb_parking_backend.dto.CreateBookingRequest;
import com.tdb_parking_backend.exception.ErrorCode;
import com.tdb_parking_backend.exception.InsufficientCapacityException;
import com.tdb_parking_backend.exception.InvalidRequestException;
import com.tdb_parking_backend.exception.ResourceNotFoundException;
import com.tdb_parking_backend.repository.BookingRepository;
import com.tdb_parking_backend.repository.ParkingWindowRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class BookingService {

    private final ParkingWindowRepository parkingWindowRepository;
    private final BookingRepository bookingRepository;
    private final Clock clock;

    @Transactional
    public BookingResponse createBooking(UUID windowId, CreateBookingRequest request) {
        List<String> normalizedVehicles = normalizeAndValidateVehicles(request.getVehicleRegistrationNumbers());
        int spacesToBook = request.getSpacesBooked() != null ? request.getSpacesBooked() : normalizedVehicles.size();

        if (spacesToBook < normalizedVehicles.size()) {
            throw new InvalidRequestException(
                    "Request validation failed",
                    "spacesBooked",
                    "must be at least the number of vehicle registration numbers (" + normalizedVehicles.size() + ")"
            );
        }

        ParkingWindow window = parkingWindowRepository.findByIdForUpdate(windowId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        ErrorCode.WINDOW_NOT_FOUND,
                        "Parking window not found with id: " + windowId
                ));

        int remaining = window.getRemainingSpaces();
        if (spacesToBook > remaining) {
            throw new InsufficientCapacityException(spacesToBook, remaining);
        }

        Instant now = Instant.now(clock);
        window.reserveSpaces(spacesToBook, now);

        SalesChannel salesChannel = request.getSalesChannel() != null
                ? request.getSalesChannel()
                : SalesChannel.ONLINE;

        Booking booking = Booking.builder()
                .parkingWindow(window)
                .pilgrimName(request.getPilgrimName().trim())
                .phoneNumber(request.getPhoneNumber().trim())
                .spacesBooked(spacesToBook)
                .salesChannel(salesChannel)
                .createdAt(now)
                .build();
        for (String registrationNumber : normalizedVehicles) {
            booking.addVehicle(registrationNumber);
        }
        Booking saved = bookingRepository.save(booking);
        return BookingResponse.from(saved);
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
}
