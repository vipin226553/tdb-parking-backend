package com.tdb_parking_backend.repository;

import com.tdb_parking_backend.model.Booking;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface BookingRepository extends JpaRepository<Booking, UUID> {

    @Query("""
            SELECT DISTINCT b FROM Booking b
            JOIN FETCH b.parkingWindow
            LEFT JOIN FETCH b.vehicles
            WHERE b.id = :id
            """)
    Optional<Booking> findByIdWithDetails(@Param("id") UUID id);

    @Query("SELECT b.parkingWindow.id FROM Booking b WHERE b.id = :id")
    Optional<UUID> findWindowIdById(@Param("id") UUID id);
}
