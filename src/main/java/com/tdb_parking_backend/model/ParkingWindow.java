package com.tdb_parking_backend.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "parking_windows")
public class ParkingWindow implements Serializable {


    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "ground_name", nullable = false, length = 100)
    private String groundName;

    @Column(name = "ground_code", nullable = false, length = 10)
    private String groundCode;

    @Column(name = "window_date", nullable = false)
    private LocalDate windowDate;

    @Column(name = "start_time", nullable = false)
    private LocalTime startTime;

    @Column(name = "capacity", nullable = false)
    private Integer capacity;

    @Builder.Default
    @Column(name = "booked_spaces", nullable = false)
    private Integer bookedSpaces = 0;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public int getRemainingSpaces() {
        return this.capacity - this.bookedSpaces;
    }

    public void reserveSpaces(int spaces, Instant now) {
        if (spaces < 1) {
            throw new IllegalArgumentException(
                    "Spaces to reserve must be at least 1"
            );
        }

        if (spaces > getRemainingSpaces()) {
            throw new IllegalStateException(
                    "Cannot reserve more spaces than remain"
            );
        }

        this.bookedSpaces += spaces;
        this.updatedAt = now;
    }

    public void releaseSpaces(int spaces, Instant now) {
        if (spaces < 1) {
            throw new IllegalArgumentException(
                    "Spaces to release must be at least 1"
            );
        }

        if (spaces > this.bookedSpaces) {
            throw new IllegalStateException(
                    "Cannot release more spaces than are currently booked"
            );
        }

        this.bookedSpaces -= spaces;
        this.updatedAt = now;
    }

    public boolean hasStarted(Instant now, ZoneId zoneId) {
        Instant windowStart = this.windowDate.atTime(this.startTime).atZone(zoneId).toInstant();
        return !now.isBefore(windowStart);
    }
}