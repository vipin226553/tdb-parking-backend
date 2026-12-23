--liquibase formatted sql

--changeset tdb:005-create-booking-idempotency-keys
CREATE TABLE booking_idempotency_keys (
    idempotency_key VARCHAR(128) NOT NULL,
    window_id UUID NOT NULL,
    booking_id UUID NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    response_status INTEGER NOT NULL,
    response_body TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_booking_idempotency_keys PRIMARY KEY (idempotency_key),
    CONSTRAINT fk_idempotency_window FOREIGN KEY (window_id) REFERENCES parking_windows (id),
    CONSTRAINT fk_idempotency_booking FOREIGN KEY (booking_id) REFERENCES bookings (id) ON DELETE CASCADE,
    CONSTRAINT chk_idempotency_status_range CHECK (response_status >= 100 AND response_status <= 599)
);

CREATE INDEX idx_booking_idempotency_keys_booking_id ON booking_idempotency_keys (booking_id);
--rollback DROP TABLE booking_idempotency_keys;
