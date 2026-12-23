package com.tdb_parking_backend.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import com.tdb_parking_backend.model.Booking;
import com.tdb_parking_backend.model.BookingStatus;
import com.tdb_parking_backend.model.BookingVehicle;
import com.tdb_parking_backend.model.SalesChannel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

@Data
@NoArgsConstructor
@Builder
@AllArgsConstructor
public class BookingResponse {

    private UUID id;

    private String receiptNumber;

    private UUID windowId;

    private String groundName;

    private LocalDate date;

    @JsonFormat(pattern = "HH:mm")
    private LocalTime startTime;

    private String pilgrimName;

    private String phoneNumber;

    private List<String> vehicleRegistrationNumbers;

    private int spacesBooked;

    private SalesChannel salesChannel;

    private BookingStatus status;

    private Instant cancelledAt;

    private int remainingSpacesInWindow;

    private Instant createdAt;

    public static BookingResponse from(Booking booking) {

        return BookingResponse.builder()
                .id(booking.getId())
                .receiptNumber(booking.getReceiptNumber())
                .windowId(booking.getParkingWindow().getId())
                .groundName(booking.getParkingWindow().getGroundName())
                .date(booking.getParkingWindow().getWindowDate())
                .startTime(booking.getParkingWindow().getStartTime())
                .pilgrimName(booking.getPilgrimName())
                .phoneNumber(booking.getPhoneNumber())
                .spacesBooked(booking.getSpacesBooked())
                .salesChannel(booking.getSalesChannel())
                .status(booking.getStatus())
                .cancelledAt(booking.getCancelledAt())
                .remainingSpacesInWindow(booking.getParkingWindow().getRemainingSpaces())
                .vehicleRegistrationNumbers(
                        booking.getVehicles()
                                .stream()
                                .map(BookingVehicle::getRegistrationNumber)
                                .toList()
                )
                .createdAt(booking.getCreatedAt())
                .build();
    }
}