--liquibase formatted sql

--changeset tdb:001-create-parking-windows
CREATE TABLE parking_windows (
    id UUID NOT NULL,
    ground_name VARCHAR(100) NOT NULL,
    window_date DATE NOT NULL,
    start_time TIME NOT NULL,
    capacity INTEGER NOT NULL,
    booked_spaces INTEGER DEFAULT 0 NOT NULL,
    version BIGINT DEFAULT 0 NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_parking_windows PRIMARY KEY (id),
    CONSTRAINT uk_parking_windows_ground_date_time UNIQUE (ground_name, window_date, start_time),
    CONSTRAINT chk_parking_windows_capacity_positive CHECK (capacity >= 1),
    CONSTRAINT chk_parking_windows_booked_range CHECK (booked_spaces >= 0 AND booked_spaces <= capacity)
);
--rollback DROP TABLE parking_windows;

--changeset tdb:002-create-bookings
CREATE TABLE bookings (
    id UUID NOT NULL,
    window_id UUID NOT NULL,
    pilgrim_name VARCHAR(100) NOT NULL,
    phone_number VARCHAR(20) NOT NULL,
    spaces_booked INTEGER NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_bookings PRIMARY KEY (id),
    CONSTRAINT fk_bookings_window FOREIGN KEY (window_id) REFERENCES parking_windows (id),
    CONSTRAINT chk_bookings_spaces_positive CHECK (spaces_booked >= 1)
);

CREATE INDEX idx_bookings_window_id ON bookings (window_id);
--rollback DROP TABLE bookings;

--changeset tdb:003-create-booking-vehicles
CREATE TABLE booking_vehicles (
    id UUID NOT NULL,
    booking_id UUID NOT NULL,
    registration_number VARCHAR(20) NOT NULL,
    CONSTRAINT pk_booking_vehicles PRIMARY KEY (id),
    CONSTRAINT fk_booking_vehicles_booking FOREIGN KEY (booking_id) REFERENCES bookings (id) ON DELETE CASCADE,
    CONSTRAINT uk_booking_vehicles_booking_reg UNIQUE (booking_id, registration_number)
);

CREATE INDEX idx_booking_vehicles_booking_id ON booking_vehicles (booking_id);
--rollback DROP TABLE booking_vehicles;
