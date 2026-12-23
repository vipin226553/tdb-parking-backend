--liquibase formatted sql

--changeset tdb:007-add-parking-window-ground-code
ALTER TABLE parking_windows ADD COLUMN ground_code VARCHAR(10);

UPDATE parking_windows
SET ground_code = COALESCE(
    NULLIF(
        SUBSTRING(
            CASE
                WHEN CHAR_LENGTH(REGEXP_REPLACE(UPPER(ground_name), '[^A-Z0-9]', '', 'g')) = 1
                    THEN CONCAT(REGEXP_REPLACE(UPPER(ground_name), '[^A-Z0-9]', '', 'g'), 'X')
                ELSE REGEXP_REPLACE(UPPER(ground_name), '[^A-Z0-9]', '', 'g')
            END,
            1,
            10
        ),
        ''
    ),
    'GRD'
)
WHERE ground_code IS NULL;

ALTER TABLE parking_windows ALTER COLUMN ground_code SET NOT NULL;
ALTER TABLE parking_windows ADD CONSTRAINT chk_parking_windows_ground_code_len
    CHECK (CHAR_LENGTH(ground_code) >= 2 AND CHAR_LENGTH(ground_code) <= 10);
ALTER TABLE parking_windows ADD CONSTRAINT chk_parking_windows_ground_code_upper
    CHECK (ground_code = UPPER(ground_code));

CREATE INDEX idx_parking_windows_ground_code ON parking_windows (ground_code);
--rollback DROP INDEX idx_parking_windows_ground_code;
--rollback ALTER TABLE parking_windows DROP CONSTRAINT chk_parking_windows_ground_code_upper;
--rollback ALTER TABLE parking_windows DROP CONSTRAINT chk_parking_windows_ground_code_len;
--rollback ALTER TABLE parking_windows DROP COLUMN ground_code;

--changeset tdb:008-create-receipt-sequences
CREATE TABLE receipt_sequences (
    ground_code VARCHAR(10) NOT NULL,
    financial_year VARCHAR(7) NOT NULL,
    last_value BIGINT DEFAULT 0 NOT NULL,
    CONSTRAINT pk_receipt_sequences PRIMARY KEY (ground_code, financial_year),
    CONSTRAINT chk_receipt_sequences_ground_code_len CHECK (CHAR_LENGTH(ground_code) >= 2 AND CHAR_LENGTH(ground_code) <= 10),
    CONSTRAINT chk_receipt_sequences_ground_code_upper CHECK (ground_code = UPPER(ground_code)),
    CONSTRAINT chk_receipt_sequences_fy_len CHECK (CHAR_LENGTH(financial_year) = 7),
    CONSTRAINT chk_receipt_sequences_last_value_non_negative CHECK (last_value >= 0)
);
--rollback DROP TABLE receipt_sequences;

--changeset tdb:009-add-booking-receipt-number
ALTER TABLE bookings ADD COLUMN receipt_number VARCHAR(40);

UPDATE bookings b
SET receipt_number = (
    SELECT pw.ground_code
        || '/'
        || CASE
            WHEN EXTRACT(MONTH FROM b.created_at) >= 4
                THEN CAST(EXTRACT(YEAR FROM b.created_at) AS INTEGER) || '-' || LPAD(CAST(MOD(CAST(EXTRACT(YEAR FROM b.created_at) AS INTEGER) + 1, 100) AS VARCHAR), 2, '0')
            ELSE (CAST(EXTRACT(YEAR FROM b.created_at) AS INTEGER) - 1) || '-' || LPAD(CAST(MOD(CAST(EXTRACT(YEAR FROM b.created_at) AS INTEGER), 100) AS VARCHAR), 2, '0')
        END
        || '/'
        || LPAD(CAST((
            SELECT COUNT(*)
            FROM bookings b2
            JOIN parking_windows pw2 ON pw2.id = b2.window_id
            WHERE pw2.ground_code = pw.ground_code
              AND (
                  CASE
                      WHEN EXTRACT(MONTH FROM b2.created_at) >= 4 THEN CAST(EXTRACT(YEAR FROM b2.created_at) AS INTEGER)
                      ELSE CAST(EXTRACT(YEAR FROM b2.created_at) AS INTEGER) - 1
                  END
              ) = (
                  CASE
                      WHEN EXTRACT(MONTH FROM b.created_at) >= 4 THEN CAST(EXTRACT(YEAR FROM b.created_at) AS INTEGER)
                      ELSE CAST(EXTRACT(YEAR FROM b.created_at) AS INTEGER) - 1
                  END
              )
              AND (b2.created_at < b.created_at OR (b2.created_at = b.created_at AND b2.id <= b.id))
        ) AS VARCHAR), 6, '0')
    FROM parking_windows pw
    WHERE pw.id = b.window_id
)
WHERE b.receipt_number IS NULL;

INSERT INTO receipt_sequences (ground_code, financial_year, last_value)
SELECT
    pw.ground_code,
    CASE
        WHEN EXTRACT(MONTH FROM b.created_at) >= 4
            THEN CAST(EXTRACT(YEAR FROM b.created_at) AS INTEGER) || '-' || LPAD(CAST(MOD(CAST(EXTRACT(YEAR FROM b.created_at) AS INTEGER) + 1, 100) AS VARCHAR), 2, '0')
        ELSE (CAST(EXTRACT(YEAR FROM b.created_at) AS INTEGER) - 1) || '-' || LPAD(CAST(MOD(CAST(EXTRACT(YEAR FROM b.created_at) AS INTEGER), 100) AS VARCHAR), 2, '0')
    END AS financial_year,
    COUNT(*) AS last_value
FROM bookings b
JOIN parking_windows pw ON pw.id = b.window_id
GROUP BY
    pw.ground_code,
    CASE
        WHEN EXTRACT(MONTH FROM b.created_at) >= 4
            THEN CAST(EXTRACT(YEAR FROM b.created_at) AS INTEGER) || '-' || LPAD(CAST(MOD(CAST(EXTRACT(YEAR FROM b.created_at) AS INTEGER) + 1, 100) AS VARCHAR), 2, '0')
        ELSE (CAST(EXTRACT(YEAR FROM b.created_at) AS INTEGER) - 1) || '-' || LPAD(CAST(MOD(CAST(EXTRACT(YEAR FROM b.created_at) AS INTEGER), 100) AS VARCHAR), 2, '0')
    END;

ALTER TABLE bookings ALTER COLUMN receipt_number SET NOT NULL;
ALTER TABLE bookings ADD CONSTRAINT uk_bookings_receipt_number UNIQUE (receipt_number);
--rollback ALTER TABLE bookings DROP CONSTRAINT uk_bookings_receipt_number;
--rollback ALTER TABLE bookings DROP COLUMN receipt_number;
