package com.tdb_parking_backend.repository;

import com.tdb_parking_backend.model.BookingIdempotencyKey;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BookingIdempotencyKeyRepository extends JpaRepository<BookingIdempotencyKey, String> {
}
