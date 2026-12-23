package com.tdb_parking_backend.service;

import com.tdb_parking_backend.model.ParkingWindow;
import com.tdb_parking_backend.dto.CreateParkingWindowRequest;
import com.tdb_parking_backend.dto.ParkingWindowResponse;
import com.tdb_parking_backend.exception.DuplicateResourceException;
import com.tdb_parking_backend.exception.InvalidRequestException;
import com.tdb_parking_backend.exception.ResourceNotFoundException;
import com.tdb_parking_backend.repository.ParkingWindowRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ParkingWindowServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-23T06:00:00Z");

    @Mock
    private ParkingWindowRepository parkingWindowRepository;

    private ParkingWindowService parkingWindowService;

    @BeforeEach
    void setUp() {
        Clock fixedClock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        parkingWindowService = new ParkingWindowService(parkingWindowRepository, fixedClock);
    }

    @Test
    void createWindow_normalizesGroundNameAndSetsFullRemainingSpaces() {
        CreateParkingWindowRequest request = new CreateParkingWindowRequest(
                "  Nilakkal Ground A  ",
                LocalDate.of(2026, 12, 24),
                LocalTime.of(8, 0),
                10
        );
        when(parkingWindowRepository.existsByGroundNameIgnoreCaseAndWindowDateAndStartTime(
                "Nilakkal Ground A", request.getDate(), request.getStartTime()
        )).thenReturn(false);
        when(parkingWindowRepository.save(any(ParkingWindow.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        ParkingWindowResponse response = parkingWindowService.createWindow(request);

        assertThat(response.getGroundName()).isEqualTo("Nilakkal Ground A");
        assertThat(response.getGroundCode()).isEqualTo(ReceiptNumberService.resolveGroundCode(null, "Nilakkal Ground A"));
        assertThat(response.getDate()).isEqualTo(LocalDate.of(2026, 12, 24));
        assertThat(response.getStartTime()).isEqualTo(LocalTime.of(8, 0));
        assertThat(response.getCapacity()).isEqualTo(10);
        assertThat(response.getBookedSpaces()).isZero();
        assertThat(response.getRemainingSpaces()).isEqualTo(10);
        assertThat(response.getCreatedAt()).isEqualTo(FIXED_NOW);
        verify(parkingWindowRepository).save(any(ParkingWindow.class));
    }

    @Test
    void createWindow_normalizesExplicitGroundCodeToUppercase() {
        CreateParkingWindowRequest request = new CreateParkingWindowRequest(
                "Nilakkal Ground A",
                "nlk",
                LocalDate.of(2026, 12, 24),
                LocalTime.of(8, 0),
                10
        );
        when(parkingWindowRepository.existsByGroundNameIgnoreCaseAndWindowDateAndStartTime(
                "Nilakkal Ground A", request.getDate(), request.getStartTime()
        )).thenReturn(false);
        when(parkingWindowRepository.save(any(ParkingWindow.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        ParkingWindowResponse response = parkingWindowService.createWindow(request);

        assertThat(response.getGroundCode()).isEqualTo("NLK");
    }

    @Test
    void createWindow_rejectsPastDate() {
        CreateParkingWindowRequest request = new CreateParkingWindowRequest(
                "Nilakkal Ground A",
                LocalDate.of(2026, 12, 22),
                LocalTime.of(8, 0),
                10
        );

        assertThatThrownBy(() -> parkingWindowService.createWindow(request))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessage("Request validation failed");
    }

    @Test
    void createWindow_rejectsDuplicateWindow() {
        CreateParkingWindowRequest request = new CreateParkingWindowRequest(
                "Nilakkal Ground A",
                LocalDate.of(2026, 12, 24),
                LocalTime.of(8, 0),
                10
        );
        when(parkingWindowRepository.existsByGroundNameIgnoreCaseAndWindowDateAndStartTime(
                "Nilakkal Ground A", request.getDate(), request.getStartTime()
        )).thenReturn(true);

        assertThatThrownBy(() -> parkingWindowService.createWindow(request))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("already exists");
    }

    @Test
    void getWindow_throwsWhenNotFound() {
        UUID missingId = UUID.randomUUID();
        when(parkingWindowRepository.findById(missingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> parkingWindowService.getWindow(missingId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining(missingId.toString());
    }
}
