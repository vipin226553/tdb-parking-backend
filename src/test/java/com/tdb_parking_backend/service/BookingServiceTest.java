package com.tdb_parking_backend.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.tdb_parking_backend.dto.BookingCreationResult;
import com.tdb_parking_backend.dto.BookingResponse;
import com.tdb_parking_backend.dto.CreateBookingRequest;
import com.tdb_parking_backend.exception.BookingCancellationNotAllowedException;
import com.tdb_parking_backend.exception.IdempotencyConflictException;
import com.tdb_parking_backend.exception.InsufficientCapacityException;
import com.tdb_parking_backend.exception.InvalidRequestException;
import com.tdb_parking_backend.exception.ResourceNotFoundException;
import com.tdb_parking_backend.model.Booking;
import com.tdb_parking_backend.model.BookingIdempotencyKey;
import com.tdb_parking_backend.model.BookingStatus;
import com.tdb_parking_backend.model.ParkingWindow;
import com.tdb_parking_backend.model.SalesChannel;
import com.tdb_parking_backend.repository.BookingIdempotencyKeyRepository;
import com.tdb_parking_backend.repository.BookingRepository;
import com.tdb_parking_backend.repository.ParkingWindowRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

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

    @Mock
    private BookingIdempotencyKeyRepository idempotencyKeyRepository;

    @Mock
    private ReceiptNumberService receiptNumberService;

    private ObjectMapper objectMapper;
    private BookingService bookingService;

    @BeforeEach
    void setUp() {
        Clock fixedClock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        BookingTransactionService transactionService = new BookingTransactionService(
                parkingWindowRepository,
                bookingRepository,
                idempotencyKeyRepository,
                receiptNumberService,
                objectMapper,
                fixedClock
        );
        bookingService = new BookingService(
                bookingRepository,
                idempotencyKeyRepository,
                transactionService,
                receiptNumberService,
                fixedClock
        );
    }

    @Test
    void createBooking_derivesSpacesFromVehicleListAndUpdatesRemaining() {
        UUID windowId = UUID.randomUUID();
        ParkingWindow window = createWindow(windowId, 10);
        when(parkingWindowRepository.findByIdForUpdate(windowId)).thenReturn(Optional.of(window));
        when(receiptNumberService.allocateNextReceiptNumber("NLK", LocalDate.of(2026, 12, 23)))
                .thenReturn("NLK/2026-27/000001");
        when(bookingRepository.save(any(Booking.class))).thenAnswer(invocation -> invocation.getArgument(0));

        CreateBookingRequest request = new CreateBookingRequest(
                "  Arjun Nair  ",
                "+919876543210",
                null,
                List.of(" kl01ab1234 ", "kl01cd5678", "KL01EF9012")
        );

        BookingResponse response = bookingService.createBooking(windowId, request);

        assertThat(response.getReceiptNumber()).isEqualTo("NLK/2026-27/000001");
        assertThat(response.getPilgrimName()).isEqualTo("Arjun Nair");
        assertThat(response.getSpacesBooked()).isEqualTo(3);
        assertThat(response.getSalesChannel()).isEqualTo(SalesChannel.ONLINE);
        assertThat(response.getRemainingSpacesInWindow()).isEqualTo(7);
        assertThat(response.getVehicleRegistrationNumbers())
                .containsExactly("KL01AB1234", "KL01CD5678", "KL01EF9012");
        assertThat(window.getBookedSpaces()).isEqualTo(3);
        assertThat(window.getRemainingSpaces()).isEqualTo(7);
        verify(idempotencyKeyRepository, never()).saveAndFlush(any());
    }

    @Test
    void createBooking_supportsExplicitSpacesGreaterThanVehicleCount() {
        UUID windowId = UUID.randomUUID();
        ParkingWindow window = createWindow(windowId, 10);
        when(parkingWindowRepository.findByIdForUpdate(windowId)).thenReturn(Optional.of(window));
        when(receiptNumberService.allocateNextReceiptNumber("NLK", LocalDate.of(2026, 12, 23)))
                .thenReturn("NLK/2026-27/000002");
        when(bookingRepository.save(any(Booking.class))).thenAnswer(invocation -> invocation.getArgument(0));

        CreateBookingRequest request = new CreateBookingRequest(
                "Arjun Nair",
                "9876543210",
                3,
                List.of("KL01AB1234"),
                SalesChannel.GATE_COUNTER
        );

        BookingResponse response = bookingService.createBooking(windowId, request);

        assertThat(response.getReceiptNumber()).isEqualTo("NLK/2026-27/000002");
        assertThat(response.getSpacesBooked()).isEqualTo(3);
        assertThat(response.getSalesChannel()).isEqualTo(SalesChannel.GATE_COUNTER);
        assertThat(response.getRemainingSpacesInWindow()).isEqualTo(7);
    }

    @Test
    void createBookingWithIdempotency_storesRecordAndReturnsOriginalSnapshotOnReplay() {
        UUID windowId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        String key = "gate-01-req-0001";
        ParkingWindow window = createWindow(windowId, 10);

        when(idempotencyKeyRepository.findById(key)).thenReturn(Optional.empty());
        when(parkingWindowRepository.findByIdForUpdate(windowId)).thenReturn(Optional.of(window));
        when(receiptNumberService.allocateNextReceiptNumber("NLK", LocalDate.of(2026, 12, 23)))
                .thenReturn("NLK/2026-27/000001");
        when(bookingRepository.save(any(Booking.class))).thenAnswer(invocation -> {
            Booking booking = invocation.getArgument(0);
            booking.setId(bookingId);
            return booking;
        });

        CreateBookingRequest request = new CreateBookingRequest(
                "Arjun Nair",
                "+919876543210",
                null,
                List.of("KL01AB1234", "KL01CD5678"),
                SalesChannel.GATE_COUNTER
        );

        BookingCreationResult firstResult = bookingService.createBookingWithIdempotency(windowId, request, key);

        assertThat(firstResult.statusCode()).isEqualTo(201);
        assertThat(firstResult.replayed()).isFalse();
        assertThat(firstResult.booking().getId()).isEqualTo(bookingId);
        assertThat(firstResult.booking().getReceiptNumber()).isEqualTo("NLK/2026-27/000001");
        assertThat(firstResult.booking().getRemainingSpacesInWindow()).isEqualTo(8);

        ArgumentCaptor<BookingIdempotencyKey> recordCaptor = ArgumentCaptor.forClass(BookingIdempotencyKey.class);
        verify(idempotencyKeyRepository).saveAndFlush(recordCaptor.capture());
        BookingIdempotencyKey storedRecord = recordCaptor.getValue();
        assertThat(storedRecord.getIdempotencyKey()).isEqualTo(key);
        assertThat(storedRecord.getWindowId()).isEqualTo(windowId);
        assertThat(storedRecord.getResponseStatus()).isEqualTo(201);

        // Simulate retry with vehicle order/case variation
        when(idempotencyKeyRepository.findById(key)).thenReturn(Optional.of(storedRecord));
        CreateBookingRequest retryRequest = new CreateBookingRequest(
                " Arjun Nair ",
                "+919876543210",
                2,
                List.of(" kl01cd5678 ", "kl01ab1234"),
                SalesChannel.GATE_COUNTER
        );

        BookingCreationResult replayResult = bookingService.createBookingWithIdempotency(windowId, retryRequest, " " + key + " ");

        assertThat(replayResult.statusCode()).isEqualTo(201);
        assertThat(replayResult.replayed()).isTrue();
        assertThat(replayResult.booking()).isEqualTo(firstResult.booking());
        assertThat(replayResult.booking().getReceiptNumber()).isEqualTo("NLK/2026-27/000001");
        verify(parkingWindowRepository).findByIdForUpdate(windowId);
        verify(receiptNumberService).allocateNextReceiptNumber("NLK", LocalDate.of(2026, 12, 23));
    }

    @Test
    void createBookingWithIdempotency_rejectsReusedKeyWithDifferentPayload() {
        UUID windowId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        String key = "gate-01-req-0002";
        ParkingWindow window = createWindow(windowId, 10);

        when(idempotencyKeyRepository.findById(key)).thenReturn(Optional.empty());
        when(parkingWindowRepository.findByIdForUpdate(windowId)).thenReturn(Optional.of(window));
        when(receiptNumberService.allocateNextReceiptNumber("NLK", LocalDate.of(2026, 12, 23)))
                .thenReturn("NLK/2026-27/000002");
        when(bookingRepository.save(any(Booking.class))).thenAnswer(invocation -> {
            Booking booking = invocation.getArgument(0);
            booking.setId(bookingId);
            return booking;
        });

        CreateBookingRequest original = new CreateBookingRequest(
                "Arjun Nair",
                "+919876543210",
                2,
                List.of("KL01AB1234"),
                SalesChannel.GATE_COUNTER
        );
        bookingService.createBookingWithIdempotency(windowId, original, key);

        ArgumentCaptor<BookingIdempotencyKey> recordCaptor = ArgumentCaptor.forClass(BookingIdempotencyKey.class);
        verify(idempotencyKeyRepository).saveAndFlush(recordCaptor.capture());
        when(idempotencyKeyRepository.findById(key)).thenReturn(Optional.of(recordCaptor.getValue()));

        CreateBookingRequest modified = new CreateBookingRequest(
                "Arjun Nair",
                "+919876543210",
                3,
                List.of("KL01AB1234"),
                SalesChannel.GATE_COUNTER
        );

        assertThatThrownBy(() -> bookingService.createBookingWithIdempotency(windowId, modified, key))
                .isInstanceOf(IdempotencyConflictException.class)
                .hasMessageContaining(key);
        verify(receiptNumberService).allocateNextReceiptNumber("NLK", LocalDate.of(2026, 12, 23));
    }

    @Test
    void createBookingWithIdempotency_handlesConcurrentInsertConflictByReplayingCommittedRecord() throws Exception {
        UUID windowId = UUID.randomUUID();
        String key = "gate-01-race-key";
        ParkingWindow window = createWindow(windowId, 10);
        CreateBookingRequest request = new CreateBookingRequest(
                "Arjun Nair",
                "+919876543210",
                1,
                List.of("KL01AB1234"),
                SalesChannel.GATE_COUNTER
        );

        BookingResponse committedResponse = BookingResponse.builder()
                .id(UUID.randomUUID())
                .receiptNumber("NLK/2026-27/000001")
                .windowId(windowId)
                .groundName("Nilakkal Ground A")
                .date(LocalDate.of(2026, 12, 24))
                .startTime(LocalTime.of(8, 0))
                .pilgrimName("Arjun Nair")
                .phoneNumber("+919876543210")
                .spacesBooked(1)
                .salesChannel(SalesChannel.GATE_COUNTER)
                .status(BookingStatus.CONFIRMED)
                .remainingSpacesInWindow(9)
                .vehicleRegistrationNumbers(List.of("KL01AB1234"))
                .createdAt(FIXED_NOW)
                .build();

        when(parkingWindowRepository.findByIdForUpdate(windowId)).thenReturn(Optional.of(window));
        when(receiptNumberService.allocateNextReceiptNumber("NLK", LocalDate.of(2026, 12, 23)))
                .thenReturn("NLK/2026-27/000002");
        when(bookingRepository.save(any(Booking.class))).thenAnswer(invocation -> {
            Booking booking = invocation.getArgument(0);
            booking.setId(committedResponse.getId());
            return booking;
        });

        ArgumentCaptor<BookingIdempotencyKey> savedCaptor = ArgumentCaptor.forClass(BookingIdempotencyKey.class);
        when(idempotencyKeyRepository.saveAndFlush(savedCaptor.capture()))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));
        when(idempotencyKeyRepository.findById(key))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.empty())
                .thenAnswer(invocation -> Optional.of(BookingIdempotencyKey.builder()
                        .idempotencyKey(key)
                        .windowId(windowId)
                        .requestHash(savedCaptor.getValue().getRequestHash())
                        .responseStatus(201)
                        .responseBody(objectMapper.writeValueAsString(committedResponse))
                        .createdAt(FIXED_NOW)
                        .build()));

        BookingCreationResult result = bookingService.createBookingWithIdempotency(windowId, request, key);

        assertThat(result.statusCode()).isEqualTo(201);
        assertThat(result.replayed()).isTrue();
        assertThat(result.booking()).isEqualTo(committedResponse);
    }

    @Test
    void createBookingWithIdempotency_rejectsBlankOrInvalidKey() {
        UUID windowId = UUID.randomUUID();
        CreateBookingRequest request = new CreateBookingRequest(
                "Arjun Nair",
                "+919876543210",
                1,
                List.of("KL01AB1234")
        );

        assertThatThrownBy(() -> bookingService.createBookingWithIdempotency(windowId, request, "   "))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("Request validation failed");

        assertThatThrownBy(() -> bookingService.createBookingWithIdempotency(windowId, request, "bad key with spaces"))
                .isInstanceOf(InvalidRequestException.class);

        assertThatThrownBy(() -> bookingService.createBookingWithIdempotency(windowId, request, "a".repeat(129)))
                .isInstanceOf(InvalidRequestException.class);

        verify(parkingWindowRepository, never()).findByIdForUpdate(any());
        verify(receiptNumberService, never()).ensureSequenceExistsForWindow(any(), any());
        verify(receiptNumberService, never()).allocateNextReceiptNumber(any(), any());
    }

    @Test
    void createBooking_rejectsWhenRequestExceedsRemainingSpaces() {
        UUID windowId = UUID.randomUUID();
        ParkingWindow window = createWindow(windowId, 10);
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
        verify(receiptNumberService, never()).allocateNextReceiptNumber(any(), any());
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
        verify(receiptNumberService, never()).ensureSequenceExistsForWindow(any(), any());
        verify(receiptNumberService, never()).allocateNextReceiptNumber(any(), any());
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
        verify(receiptNumberService, never()).ensureSequenceExistsForWindow(any(), any());
        verify(receiptNumberService, never()).allocateNextReceiptNumber(any(), any());
    }

    @Test
    void getBooking_throwsWhenNotFound() {
        UUID missingId = UUID.randomUUID();
        when(bookingRepository.findByIdWithDetails(missingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> bookingService.getBooking(missingId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining(missingId.toString());
    }

    @Test
    void cancelBooking_releasesSpacesAndMarksBookingCancelled() {
        UUID windowId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        ParkingWindow window = createWindow(windowId, 3);
        window.reserveSpaces(3, FIXED_NOW);

        Booking booking = createBooking(bookingId, window, 3);
        when(bookingRepository.findWindowIdById(bookingId)).thenReturn(Optional.of(windowId));
        when(parkingWindowRepository.findByIdForUpdate(windowId)).thenReturn(Optional.of(window));
        when(bookingRepository.findByIdWithDetails(bookingId)).thenReturn(Optional.of(booking));

        BookingResponse response = bookingService.cancelBooking(bookingId);

        assertThat(response.getId()).isEqualTo(bookingId);
        assertThat(response.getReceiptNumber()).isEqualTo("NLK/2026-27/000001");
        assertThat(response.getStatus()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(response.getCancelledAt()).isEqualTo(FIXED_NOW);
        assertThat(response.getSpacesBooked()).isEqualTo(3);
        assertThat(response.getRemainingSpacesInWindow()).isEqualTo(3);
        assertThat(window.getBookedSpaces()).isZero();
        assertThat(window.getRemainingSpaces()).isEqualTo(3);
        verify(receiptNumberService, never()).allocateNextReceiptNumber(any(), any());
    }

    @Test
    void cancelBooking_isIdempotentWhenAlreadyCancelledEvenAfterWindowStarts() {
        UUID windowId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        Instant originalCancelTime = Instant.parse("2026-12-23T05:00:00Z");
        ParkingWindow window = ParkingWindow.builder()
                .id(windowId)
                .groundName("Nilakkal Ground A")
                .groundCode("NLK")
                .windowDate(LocalDate.of(2026, 12, 23))
                .startTime(LocalTime.of(6, 0))
                .capacity(5)
                .bookedSpaces(2)
                .createdAt(FIXED_NOW.minusSeconds(7200))
                .updatedAt(originalCancelTime)
                .build();

        Booking booking = createBooking(bookingId, window, 3);
        booking.cancel(originalCancelTime);

        when(bookingRepository.findWindowIdById(bookingId)).thenReturn(Optional.of(windowId));
        when(parkingWindowRepository.findByIdForUpdate(windowId)).thenReturn(Optional.of(window));
        when(bookingRepository.findByIdWithDetails(bookingId)).thenReturn(Optional.of(booking));

        BookingResponse response = bookingService.cancelBooking(bookingId);

        assertThat(response.getReceiptNumber()).isEqualTo("NLK/2026-27/000001");
        assertThat(response.getStatus()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(response.getCancelledAt()).isEqualTo(originalCancelTime);
        assertThat(response.getRemainingSpacesInWindow()).isEqualTo(3);
        assertThat(window.getBookedSpaces()).isEqualTo(2);
        verify(receiptNumberService, never()).allocateNextReceiptNumber(any(), any());
    }

    @Test
    void cancelBooking_rejectsWhenWindowHasStartedOrIsAtStartTime() {
        UUID windowId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        // FIXED_NOW is 2026-12-23T06:30:00Z -> exact start time counts as started.
        ParkingWindow startedWindow = ParkingWindow.builder()
                .id(windowId)
                .groundName("Nilakkal Ground A")
                .groundCode("NLK")
                .windowDate(LocalDate.of(2026, 12, 23))
                .startTime(LocalTime.of(6, 30))
                .capacity(5)
                .bookedSpaces(3)
                .createdAt(FIXED_NOW.minusSeconds(3600))
                .updatedAt(FIXED_NOW.minusSeconds(3600))
                .build();

        Booking booking = createBooking(bookingId, startedWindow, 3);
        when(bookingRepository.findWindowIdById(bookingId)).thenReturn(Optional.of(windowId));
        when(parkingWindowRepository.findByIdForUpdate(windowId)).thenReturn(Optional.of(startedWindow));
        when(bookingRepository.findByIdWithDetails(bookingId)).thenReturn(Optional.of(booking));

        assertThatThrownBy(() -> bookingService.cancelBooking(bookingId))
                .isInstanceOf(BookingCancellationNotAllowedException.class)
                .hasMessageContaining(bookingId.toString());

        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(booking.getCancelledAt()).isNull();
        assertThat(startedWindow.getBookedSpaces()).isEqualTo(3);
    }

    @Test
    void cancelBooking_throwsWhenBookingNotFound() {
        UUID missingId = UUID.randomUUID();
        when(bookingRepository.findWindowIdById(missingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> bookingService.cancelBooking(missingId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining(missingId.toString());
        verify(parkingWindowRepository, never()).findByIdForUpdate(any());
    }

    private Booking createBooking(UUID bookingId, ParkingWindow window, int spaces) {
        Booking booking = Booking.builder()
                .id(bookingId)
                .parkingWindow(window)
                .receiptNumber("NLK/2026-27/000001")
                .pilgrimName("Arjun Nair")
                .phoneNumber("+919876543210")
                .spacesBooked(spaces)
                .salesChannel(SalesChannel.ONLINE)
                .createdAt(FIXED_NOW.minusSeconds(600))
                .build();
        booking.addVehicle("KL01AB1234");
        return booking;
    }

    private ParkingWindow createWindow(UUID windowId, int capacity) {
        return ParkingWindow.builder()
                .id(windowId)
                .groundName("Nilakkal Ground A")
                .groundCode("NLK")
                .windowDate(LocalDate.of(2026, 12, 24))
                .startTime(LocalTime.of(8, 0))
                .capacity(capacity)
                .bookedSpaces(0)
                .createdAt(FIXED_NOW)
                .updatedAt(FIXED_NOW)
                .build();
    }
}
