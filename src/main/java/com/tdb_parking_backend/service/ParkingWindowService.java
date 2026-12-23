package com.tdb_parking_backend.service;

import com.tdb_parking_backend.model.ParkingWindow;
import com.tdb_parking_backend.dto.CreateParkingWindowRequest;
import com.tdb_parking_backend.dto.ParkingWindowResponse;
import com.tdb_parking_backend.exception.DuplicateResourceException;
import com.tdb_parking_backend.exception.ErrorCode;
import com.tdb_parking_backend.exception.InvalidRequestException;
import com.tdb_parking_backend.exception.ResourceNotFoundException;
import com.tdb_parking_backend.repository.ParkingWindowRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ParkingWindowService {

    private final ParkingWindowRepository parkingWindowRepository;
    private final Clock clock;

    @Transactional
    public ParkingWindowResponse createWindow(CreateParkingWindowRequest request) {
        String normalizedGroundName = request.getGroundName().trim();
        String groundCode = ReceiptNumberService.resolveGroundCode(request.getGroundCode(), normalizedGroundName);
        LocalDate today = LocalDate.now(clock);
        if (request.getDate().isBefore(today)) {
            throw new InvalidRequestException(
                    "Request validation failed",
                    "date",
                    "must be today or a future date"
            );
        }

        if (parkingWindowRepository.existsByGroundNameIgnoreCaseAndWindowDateAndStartTime(
                normalizedGroundName,
                request.getDate(),
                request.getStartTime()
        )) {
            throw new DuplicateResourceException(
                    ErrorCode.WINDOW_ALREADY_EXISTS,
                    "A parking window already exists for ground '" + normalizedGroundName
                            + "' on " + request.getDate() + " at " + request.getStartTime()
            );
        }

        Instant now = Instant.now(clock);
        ParkingWindow window = ParkingWindow.builder()
                .groundName(normalizedGroundName)
                .groundCode(groundCode)
                .windowDate(request.getDate())
                .startTime(request.getStartTime())
                .capacity(request.getCapacity())
                .bookedSpaces(0)
                .createdAt(now)
                .updatedAt(now)
                .build();
        ParkingWindow saved = parkingWindowRepository.save(window);
        return ParkingWindowResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public ParkingWindowResponse getWindow(UUID windowId) {
        ParkingWindow window = parkingWindowRepository.findById(windowId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        ErrorCode.WINDOW_NOT_FOUND,
                        "Parking window not found with id: " + windowId
                ));
        return ParkingWindowResponse.from(window);
    }
}
