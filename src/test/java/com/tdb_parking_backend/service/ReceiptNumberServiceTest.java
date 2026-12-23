package com.tdb_parking_backend.service;

import com.tdb_parking_backend.exception.InvalidRequestException;
import com.tdb_parking_backend.model.ReceiptSequence;
import com.tdb_parking_backend.model.ReceiptSequenceId;
import com.tdb_parking_backend.repository.ParkingWindowRepository;
import com.tdb_parking_backend.repository.ReceiptSequenceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReceiptNumberServiceTest {

    @Mock
    private ParkingWindowRepository parkingWindowRepository;

    @Mock
    private ReceiptSequenceRepository receiptSequenceRepository;

    @Mock
    private ReceiptSequenceBootstrapService bootstrapService;

    private ReceiptNumberService receiptNumberService;

    @BeforeEach
    void setUp() {
        receiptNumberService = new ReceiptNumberService(
                parkingWindowRepository,
                receiptSequenceRepository,
                bootstrapService
        );
    }

    @ParameterizedTest
    @CsvSource({
            "2026-03-31, 2025-26",
            "2026-04-01, 2026-27",
            "2026-12-23, 2026-27",
            "2027-01-01, 2026-27",
            "2027-03-31, 2026-27",
            "2027-04-01, 2027-28",
            "2099-04-01, 2099-00",
            "2100-03-31, 2099-00",
            "2100-04-01, 2100-01"
    })
    void calculateFinancialYear_followsAprilToMarchBoundary(LocalDate date, String expectedFy) {
        assertThat(ReceiptNumberService.calculateFinancialYear(date)).isEqualTo(expectedFy);
    }

    @Test
    void formatReceiptNumber_zeroPadsToSixDigitsAndPreservesLargerNumbers() {
        assertThat(ReceiptNumberService.formatReceiptNumber("NLK", "2027-28", 1L))
                .isEqualTo("NLK/2027-28/000001");
        assertThat(ReceiptNumberService.formatReceiptNumber("NLK", "2026-27", 312L))
                .isEqualTo("NLK/2026-27/000312");
        assertThat(ReceiptNumberService.formatReceiptNumber("NLK", "2026-27", 1_000_000L))
                .isEqualTo("NLK/2026-27/1000000");
    }

    @Test
    void resolveGroundCode_normalizesExplicitCodeAndValidatesFormat() {
        assertThat(ReceiptNumberService.resolveGroundCode("  nlk  ", "Nilakkal Ground A"))
                .isEqualTo("NLK");
        assertThat(ReceiptNumberService.resolveGroundCode("p2", "Pamba"))
                .isEqualTo("P2");

        assertThatThrownBy(() -> ReceiptNumberService.resolveGroundCode("A", "Nilakkal"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> ReceiptNumberService.resolveGroundCode("NLK-01", "Nilakkal"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> ReceiptNumberService.resolveGroundCode("ABCDEFGHIJK", "Nilakkal"))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void resolveGroundCode_derivesDeterministicUniqueFallbackCodesWhenOmitted() {
        assertThat(ReceiptNumberService.resolveGroundCode(null, "Ground A")).isEqualTo("GROUNDA");
        assertThat(ReceiptNumberService.resolveGroundCode(null, "Ground B")).isEqualTo("GROUNDB");
        assertThat(ReceiptNumberService.resolveGroundCode(null, "A")).isEqualTo("AX");

        String longA1 = ReceiptNumberService.resolveGroundCode(null, "Nilakkal Ground A");
        String longA2 = ReceiptNumberService.resolveGroundCode(null, "nilakkal ground a");
        String longB = ReceiptNumberService.resolveGroundCode(null, "Nilakkal Ground B");

        assertThat(longA1).isEqualTo(longA2).hasSize(10);
        assertThat(longB).hasSize(10).isNotEqualTo(longA1);
        assertThatThrownBy(() -> ReceiptNumberService.resolveGroundCode(null, "---"))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void ensureSequenceExists_ignoresConcurrentBootstrapConflict() {
        LocalDate date = LocalDate.of(2027, 4, 1);
        ReceiptSequenceId id = new ReceiptSequenceId("NLK", "2027-28");
        when(receiptSequenceRepository.existsById(id)).thenReturn(false);
        doThrow(new DataIntegrityViolationException("duplicate key"))
                .when(bootstrapService)
                .insertInitialRow("NLK", "2027-28");

        receiptNumberService.ensureSequenceExists("NLK", date);

        verify(bootstrapService).insertInitialRow("NLK", "2027-28");
    }

    @Test
    void ensureSequenceExists_skipsBootstrapWhenRowAlreadyExists() {
        LocalDate date = LocalDate.of(2027, 3, 31);
        ReceiptSequenceId id = new ReceiptSequenceId("NLK", "2026-27");
        when(receiptSequenceRepository.existsById(id)).thenReturn(true);

        receiptNumberService.ensureSequenceExists("NLK", date);

        verify(bootstrapService, never()).insertInitialRow("NLK", "2026-27");
    }

    @Test
    void allocateNextReceiptNumber_incrementsLockedSequenceRow() {
        ReceiptSequence sequence = ReceiptSequence.builder()
                .groundCode("NLK")
                .financialYear("2026-27")
                .lastValue(311L)
                .build();
        when(receiptSequenceRepository.findByKeyForUpdate("NLK", "2026-27"))
                .thenReturn(Optional.of(sequence));

        String receiptNumber = receiptNumberService.allocateNextReceiptNumber("NLK", LocalDate.of(2027, 3, 31));

        assertThat(receiptNumber).isEqualTo("NLK/2026-27/000312");
        assertThat(sequence.getLastValue()).isEqualTo(312L);
    }

    @Test
    void allocateNextReceiptNumber_throwsWhenSequenceRowMissing() {
        when(receiptSequenceRepository.findByKeyForUpdate("NLK", "2026-27"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> receiptNumberService.allocateNextReceiptNumber("NLK", LocalDate.of(2027, 3, 31)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("NLK")
                .hasMessageContaining("2026-27");
    }

    @Test
    void ensureSequenceExistsForWindow_doesNothingWhenWindowNotFound() {
        UUID missingWindowId = UUID.randomUUID();
        when(parkingWindowRepository.findGroundCodeById(missingWindowId)).thenReturn(Optional.empty());

        receiptNumberService.ensureSequenceExistsForWindow(missingWindowId, LocalDate.of(2027, 4, 1));

        verify(bootstrapService, never()).insertInitialRow(any(), any());
    }
}
