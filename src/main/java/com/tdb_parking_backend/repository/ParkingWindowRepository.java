package com.tdb_parking_backend.repository;

import com.tdb_parking_backend.model.ParkingWindow;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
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
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "5000"))
    @Query("SELECT pw FROM ParkingWindow pw WHERE pw.id = :id")
    Optional<ParkingWindow> findByIdForUpdate(@Param("id") UUID id);

    @Query("SELECT pw.groundCode FROM ParkingWindow pw WHERE pw.id = :id")
    Optional<String> findGroundCodeById(@Param("id") UUID id);
}
