package com.tdb_parking_backend.service;

import com.tdb_parking_backend.model.Booking;
import com.tdb_parking_backend.model.ParkingWindow;
import com.tdb_parking_backend.model.SalesChannel;
import com.tdb_parking_backend.dto.BookingResponse;
import com.tdb_parking_backend.dto.CreateBookingRequest;
import com.tdb_parking_backend.exception.InsufficientCapacityException;
import com.tdb_parking_backend.exception.InvalidRequestException;
import com.tdb_parking_backend.exception.ResourceNotFoundException;
import com.tdb_parking_backend.repository.BookingRepository;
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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BookingServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-23T06:30:00Z");

    @Mock
    private ParkingWindowRepository parkingWindowRepository;

    @Mock
    private BookingRepository bookingRepository;

    private BookingService bookingService;

    @BeforeEach
    void setUp() {
        Clock fixedClock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        bookingService = new BookingService(parkingWindowRepository, bookingRepository, fixedClock);
    }

    @Test
    void createBooking_derivesSpacesFromVehicleListAndUpdatesRemaining() {
        UUID windowId = UUID.randomUUID();
        ParkingWindow window = ParkingWindow.builder()
                .groundName("Nilakkal Ground A")
                .windowDate(LocalDate.of(2026, 12, 24))
                .startTime(LocalTime.of(8, 0))
                .capacity(10)
                .bookedSpaces(0)
                .createdAt(FIXED_NOW)
                .updatedAt(FIXED_NOW)
                .build();
        when(parkingWindowRepository.findByIdForUpdate(windowId)).thenReturn(Optional.of(window));
        when(bookingRepository.save(any(Booking.class))).thenAnswer(invocation -> invocation.getArgument(0));

        CreateBookingRequest request = new CreateBookingRequest(
                "  Arjun Nair  ",
                "+919876543210",
                null,
                List.of(" kl01ab1234 ", "kl01cd5678", "KL01EF9012")
        );

        BookingResponse response = bookingService.createBooking(windowId, request);

        assertThat(response.getPilgrimName()).isEqualTo("Arjun Nair");
        assertThat(response.getSpacesBooked()).isEqualTo(3);
        assertThat(response.getSalesChannel()).isEqualTo(SalesChannel.ONLINE);
        assertThat(response.getRemainingSpacesInWindow()).isEqualTo(7);
        assertThat(response.getVehicleRegistrationNumbers())
                .containsExactly("KL01AB1234", "KL01CD5678", "KL01EF9012");
        assertThat(window.getBookedSpaces()).isEqualTo(3);
        assertThat(window.getRemainingSpaces()).isEqualTo(7);
    }

    @Test
    void createBooking_supportsExplicitSpacesGreaterThanVehicleCount() {
        UUID windowId = UUID.randomUUID();
        ParkingWindow window = ParkingWindow.builder()
                .groundName("Nilakkal Ground A")
                .windowDate(LocalDate.of(2026, 12, 24))
                .startTime(LocalTime.of(8, 0))
                .capacity(10)
                .bookedSpaces(0)
                .createdAt(FIXED_NOW)
                .updatedAt(FIXED_NOW)
                .build();
        when(parkingWindowRepository.findByIdForUpdate(windowId)).thenReturn(Optional.of(window));
        when(bookingRepository.save(any(Booking.class))).thenAnswer(invocation -> invocation.getArgument(0));

        CreateBookingRequest request = new CreateBookingRequest(
                "Arjun Nair",
                "9876543210",
                3,
                List.of("KL01AB1234"),
                SalesChannel.GATE_COUNTER
        );

        BookingResponse response = bookingService.createBooking(windowId, request);

        assertThat(response.getSpacesBooked()).isEqualTo(3);
        assertThat(response.getSalesChannel()).isEqualTo(SalesChannel.GATE_COUNTER);
        assertThat(response.getRemainingSpacesInWindow()).isEqualTo(7);
    }

    @Test
    void createBooking_rejectsWhenRequestExceedsRemainingSpaces() {
        UUID windowId = UUID.randomUUID();
        ParkingWindow window = ParkingWindow.builder()
                .groundName("Nilakkal Ground A")
                .windowDate(LocalDate.of(2026, 12, 24))
                .startTime(LocalTime.of(8, 0))
                .capacity(10)
                .bookedSpaces(0)
                .createdAt(FIXED_NOW)
                .updatedAt(FIXED_NOW)
                .build();
        window.reserveSpaces(7, FIXED_NOW);
        when(parkingWindowRepository.findByIdForUpdate(windowId)).thenReturn(Optional.of(window));

        CreateBookingRequest request = new CreateBookingRequest(
                "Meera Menon",
                "9876543211",
                4,
                List.of("KL02AA1111")
        );

        assertThatThrownBy(() -> bookingService.createBooking(windowId, request))
                .isInstanceOf(InsufficientCapacityException.class)
                .hasMessageContaining("Requested 4 space(s), but only 3 remain");
        verify(bookingRepository, never()).save(any());
        assertThat(window.getRemainingSpaces()).isEqualTo(3);
    }

    @Test
    void createBooking_rejectsSpacesLessThanVehicleCount() {
        UUID windowId = UUID.randomUUID();
        CreateBookingRequest request = new CreateBookingRequest(
                "Meera Menon",
                "9876543211",
                1,
                List.of("KL02AA1111", "KL02BB2222")
        );

        assertThatThrownBy(() -> bookingService.createBooking(windowId, request))
                .isInstanceOf(InvalidRequestException.class);
        verify(parkingWindowRepository, never()).findByIdForUpdate(any());
    }

    @Test
    void createBooking_rejectsDuplicateVehicleRegistrationsIgnoringCase() {
        UUID windowId = UUID.randomUUID();
        CreateBookingRequest request = new CreateBookingRequest(
                "Meera Menon",
                "9876543211",
                null,
                List.of("kl02aa1111", " KL02AA1111 ")
        );

        assertThatThrownBy(() -> bookingService.createBooking(windowId, request))
                .isInstanceOf(InvalidRequestException.class);
        verify(parkingWindowRepository, never()).findByIdForUpdate(any());
    }

    @Test
    void getBooking_throwsWhenNotFound() {
        UUID missingId = UUID.randomUUID();
        when(bookingRepository.findByIdWithDetails(missingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> bookingService.getBooking(missingId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining(missingId.toString());
    }
}
