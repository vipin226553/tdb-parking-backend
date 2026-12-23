package com.tdb_parking_backend.repository;

import com.tdb_parking_backend.model.ParkingWindow;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Optional;
import java.util.UUID;

public interface ParkingWindowRepository extends JpaRepository<ParkingWindow, UUID> {

    boolean existsByGroundNameIgnoreCaseAndWindowDateAndStartTime(
            String groundName,
            LocalDate windowDate,
            LocalTime startTime
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT pw FROM ParkingWindow pw WHERE pw.id = :id")
    Optional<ParkingWindow> findByIdForUpdate(@Param("id") UUID id);
}
