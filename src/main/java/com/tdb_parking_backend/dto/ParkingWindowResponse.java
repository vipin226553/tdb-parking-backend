package com.tdb_parking_backend.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import com.tdb_parking_backend.model.ParkingWindow;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ParkingWindowResponse {

    private UUID id;

    private String groundName;

    private String groundCode;

    @JsonFormat(pattern = "yyyy-MM-dd")
    private LocalDate date;

    @JsonFormat(pattern = "HH:mm")
    private LocalTime startTime;

    private int capacity;

    private int bookedSpaces;

    private int remainingSpaces;

    private Instant createdAt;

    private Instant updatedAt;
    public static ParkingWindowResponse from(ParkingWindow window) {

        return ParkingWindowResponse.builder()
                .id(window.getId())
                .groundName(window.getGroundName())
                .groundCode(window.getGroundCode())
                .date(window.getWindowDate())
                .startTime(window.getStartTime())
                .capacity(window.getCapacity())
                .bookedSpaces(window.getBookedSpaces())
                .remainingSpaces(
                        window.getCapacity() - window.getBookedSpaces()
                )
                .createdAt(window.getCreatedAt())
                .updatedAt(window.getUpdatedAt())
                .build();
    }
}