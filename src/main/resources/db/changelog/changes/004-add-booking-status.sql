--liquibase formatted sql

--changeset tdb:006-add-booking-status
ALTER TABLE bookings ADD COLUMN status VARCHAR(20) DEFAULT 'CONFIRMED' NOT NULL;
ALTER TABLE bookings ADD COLUMN cancelled_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE bookings ADD CONSTRAINT chk_bookings_status CHECK (status IN ('CONFIRMED', 'CANCELLED'));
ALTER TABLE bookings ADD CONSTRAINT chk_bookings_cancelled_at_consistency CHECK (
    (status = 'CONFIRMED' AND cancelled_at IS NULL)
    OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL)
);
--rollback ALTER TABLE bookings DROP CONSTRAINT chk_bookings_cancelled_at_consistency;
--rollback ALTER TABLE bookings DROP CONSTRAINT chk_bookings_status;
--rollback ALTER TABLE bookings DROP COLUMN cancelled_at;
--rollback ALTER TABLE bookings DROP COLUMN status;
