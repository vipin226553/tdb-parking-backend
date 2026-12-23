package com.tdb_parking_backend.model;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "bookings")
public class Booking implements Serializable {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "window_id", nullable = false, updatable = false)
    private ParkingWindow parkingWindow;

    @Column(name = "receipt_number", nullable = false, unique = true, updatable = false, length = 40)
    private String receiptNumber;

    @Column(name = "pilgrim_name", nullable = false, length = 100)
    private String pilgrimName;

    @Column(name = "phone_number", nullable = false, length = 20)
    private String phoneNumber;

    @Column(name = "spaces_booked", nullable = false)
    private Integer spacesBooked;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "sales_channel", nullable = false, length = 20)
    private SalesChannel salesChannel = SalesChannel.ONLINE;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private BookingStatus status = BookingStatus.CONFIRMED;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Builder.Default
    @OneToMany(mappedBy = "booking", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("registrationNumber ASC")
    private List<BookingVehicle> vehicles = new ArrayList<>();

    public void addVehicle(String registrationNumber) {
        this.vehicles.add(
                BookingVehicle.builder()
                        .booking(this)
                        .registrationNumber(registrationNumber)
                        .build()
        );
    }

    public boolean isCancelled() {
        return this.status == BookingStatus.CANCELLED;
    }

    public void cancel(Instant now) {
        if (isCancelled()) {
            throw new IllegalStateException("Booking is already cancelled");
        }
        this.status = BookingStatus.CANCELLED;
        this.cancelledAt = now;
    }

    public List<String> getVehicleRegistrationNumbers() {
        return Collections.unmodifiableList(
                this.vehicles.stream()
                        .map(BookingVehicle::getRegistrationNumber)
                        .toList()
        );
    }
}