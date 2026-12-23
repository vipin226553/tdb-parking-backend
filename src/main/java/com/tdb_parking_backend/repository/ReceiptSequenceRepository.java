package com.tdb_parking_backend.repository;

import com.tdb_parking_backend.model.ReceiptSequence;
import com.tdb_parking_backend.model.ReceiptSequenceId;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface ReceiptSequenceRepository extends JpaRepository<ReceiptSequence, ReceiptSequenceId> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "5000"))
    @Query("""
            SELECT rs FROM ReceiptSequence rs
            WHERE rs.groundCode = :groundCode
              AND rs.financialYear = :financialYear
            """)
    Optional<ReceiptSequence> findByKeyForUpdate(
            @Param("groundCode") String groundCode,
            @Param("financialYear") String financialYear
    );
}
