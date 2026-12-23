--liquibase formatted sql

--changeset tdb:004-add-booking-sales-channel
ALTER TABLE bookings ADD COLUMN sales_channel VARCHAR(20) DEFAULT 'ONLINE' NOT NULL;
ALTER TABLE bookings ADD CONSTRAINT chk_bookings_sales_channel CHECK (sales_channel IN ('ONLINE', 'GATE_COUNTER'));
--rollback ALTER TABLE bookings DROP CONSTRAINT chk_bookings_sales_channel;
--rollback ALTER TABLE bookings DROP COLUMN sales_channel;
