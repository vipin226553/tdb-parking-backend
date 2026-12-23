# tdb-parking-backend

## Sequential Receipt Numbering

Every confirmed booking is assigned an immutable, audit-friendly receipt number in the format:

```text
{GROUND_CODE}/{FINANCIAL_YEAR}/{SEQUENCE}
```

Example: `NLK/2026-27/000312`

- **`GROUND_CODE`**: 2–10 uppercase alphanumeric characters identifying the parking ground (for example `NLK`, `PMB`).
- **`FINANCIAL_YEAR`**: Indian financial year running from **1 April to 31 March** (`YYYY-YY`, for example `2026-27`, `2027-28`).
- **`SEQUENCE`**: Monotonically increasing counter **per parking ground per financial year**, zero-padded to 6 digits (`000001`–`999999`). Numbers above `999999` expand naturally without truncating or wrapping (`1000000`, etc.).

### Ground Code Rules

- `POST /api/v1/parking-windows` accepts an optional `groundCode` field (validated against `^[A-Za-z0-9]{2,10}$` and normalized to uppercase, e.g., `"nlk"` → `"NLK"`).
- Multiple parking windows with the same `groundCode` (for example morning and evening slots on the same ground) **share** a single receipt sequence for a given financial year.
- Distinct `groundCode` values (for example `NLK` and `PMB`) maintain **independent** sequences starting at `000001`.
- For backwards compatibility, if `groundCode` is omitted when creating a parking window, a deterministic fallback code is derived from `groundName`:
  - Uppercased and stripped of non-alphanumeric characters.
  - 1 character → padded with `X` (e.g., `"A"` → `"AX"`).
  - 2–10 characters → used directly (e.g., `"Ground A"` → `"GROUNDA"`, `"Ground B"` → `"GROUNDB"`).
  - Longer than 10 characters → first 6 characters + first 4 uppercase hex characters of SHA-256 of the uppercased `groundName`, ensuring distinct long names do not collide while identical names (ignoring case) always map to the same code.
- Supplying an invalid `groundCode` (such as `"N"`, `"NLK-01"`, blank, or >10 characters) returns `400 Bad Request` with `VALIDATION_ERROR`.

### Financial Year Boundary Rules

The financial year is derived from the **booking creation timestamp (`createdAt`)** in the application's configured `Clock` timezone (`UTC` by default in `TimeConfig`). Using the booking creation date ensures a receipt belongs to the financial year in which the transaction occurred, even if the parking window date is in the next fiscal year.

| Booking Date | Financial Year | Example Receipt Number |
| --- | --- | --- |
| `2026-03-31` | `2025-26` | `NLK/2025-26/000999` |
| `2026-04-01` | `2026-27` | `NLK/2026-27/000001` |
| `2026-12-23` | `2026-27` | `NLK/2026-27/000312` |
| `2027-01-01` | `2026-27` | `NLK/2026-27/000313` |
| `2027-03-31` | `2026-27` | `NLK/2026-27/000314` |
| `2027-04-01` | `2027-28` | `NLK/2027-28/000001` |
| `2099-04-01` | `2099-00` | `NLK/2099-00/000001` |
| `2100-03-31` | `2099-00` | `NLK/2099-00/000002` |
| `2100-04-01` | `2100-01` | `NLK/2100-01/000001` |

> **Timezone note**: `TimeConfig` currently uses `Clock.systemUTC()` consistently across all features (window start checks, timestamps, and receipt financial year). If business rules require IST (`Asia/Kolkata`) fiscal midnight cutoffs in production, update the `Clock` bean in `TimeConfig`.

### Concurrency, Uniqueness, and Gap-Free Design

Auditors reject **duplicates** and question **gaps**. Standard database `SEQUENCE` / `SERIAL` / `AUTO_INCREMENT` objects are **not** used because they are non-transactional and permanently burn numbers whenever a transaction rolls back.

Instead, receipt numbers are allocated using a transactional counter table (`receipt_sequences`):

1. **Single timestamp capture**: `BookingService` captures `Instant now = Instant.now(clock)` once and derives `bookingDate`, ensuring counter initialization and allocation agree on the exact same financial year even across midnight on 31 March → 1 April.
2. **Pre-transaction row bootstrap (no pool deadlock)**: Before opening the booking transaction, `ReceiptNumberService.ensureSequenceExistsForWindow(...)` ensures `(ground_code, financial_year, last_value = 0)` exists. Concurrent initializers catch `DataIntegrityViolationException` outside the insert transaction boundary. Because this completes before acquiring the booking connection, a single request never holds two HikariCP connections simultaneously—preventing pool deadlocks under high concurrency (for example 50 concurrent threads against `maximum-pool-size: 10`).
3. **Strict hierarchical lock order (no deadlocks)**: Inside `BookingTransactionService.createBookingTransactional(...)`, locks are always acquired in the same order:
   1. `parking_windows` row (`PESSIMISTIC_WRITE`, 5000 ms timeout)
   2. `receipt_sequences` row (`PESSIMISTIC_WRITE`, 5000 ms timeout)
   Cancellation only acquires `parking_windows` and never locks `receipt_sequences`.
4. **Atomic increment & rollback (zero gaps)**: The sequence row is incremented **only after** idempotency replay checks and capacity checks pass. The `UPDATE receipt_sequences`, `INSERT bookings`, `UPDATE parking_windows`, and optional `INSERT booking_idempotency_keys` execute in the **same ACID transaction**. If any step fails (capacity exceeded, idempotency conflict, constraint violation, network/app crash), PostgreSQL rolls back the counter increment along with the booking insert.
5. **Database uniqueness guard**: `bookings.receipt_number` has a `NOT NULL` and `UNIQUE` constraint (`uk_bookings_receipt_number`), preventing duplicates across single and multiple application instances sharing the same PostgreSQL database.
6. **Idempotent retries**: Replaying a booking request with the same `Idempotency-Key` returns the exact original `BookingResponse` (including its original `receiptNumber`) without touching `receipt_sequences`. Concurrent cross-window retries with the same key roll back the losing transaction's sequence increment cleanly.
7. **Cancellations**: Soft-cancelled bookings keep their original `receiptNumber` permanently and never decrement or reuse sequence numbers. Auditors see an unbroken sequence with cancelled entries marked `status = CANCELLED` and a `cancelledAt` timestamp.

### Database Schema & Liquibase Migration

Migration file: `src/main/resources/db/changelog/changes/005-add-receipt-number.sql`

- **`tdb:007-add-parking-window-ground-code`**:
  - Adds `ground_code VARCHAR(10) NOT NULL` to `parking_windows` (with portable backfill for any pre-existing rows).
  - Adds length (`2..10`), uppercase (`ground_code = UPPER(ground_code)`) check constraints, and index `idx_parking_windows_ground_code`.
- **`tdb:008-create-receipt-sequences`**:
  - Creates `receipt_sequences (ground_code, financial_year, last_value)` with composite PK `(ground_code, financial_year)` and non-negative/format check constraints.
- **`tdb:009-add-booking-receipt-number`**:
  - Adds `receipt_number VARCHAR(40) NOT NULL` to `bookings` (with deterministic backfill and `receipt_sequences` seeding for any pre-existing rows).
  - Adds unique constraint `uk_bookings_receipt_number`.

### API Examples

#### Create Parking Window (`POST /api/v1/parking-windows`)

Request (`groundCode` is optional):

```json
{
  "groundName": "Nilakkal Ground A",
  "groundCode": "NLK",
  "date": "2027-04-05",
  "startTime": "08:00",
  "capacity": 100
}
```

Response (`201 Created`):

```json
{
  "id": "d2c8f4a1-6e7b-4c8d-9e0f-1a2b3c4d5e6f",
  "groundName": "Nilakkal Ground A",
  "groundCode": "NLK",
  "date": "2027-04-05",
  "startTime": "08:00",
  "capacity": 100,
  "bookedSpaces": 0,
  "remainingSpaces": 100,
  "createdAt": "2027-03-31T23:55:00Z",
  "updatedAt": "2027-03-31T23:55:00Z"
}
```

#### Create Booking (`POST /api/v1/parking-windows/{windowId}/bookings`)

Response (`201 Created`):

```json
{
  "id": "b1a7e3c2-4f5a-4b6c-8d9e-0f1a2b3c4d5e",
  "receiptNumber": "NLK/2026-27/000001",
  "windowId": "d2c8f4a1-6e7b-4c8d-9e0f-1a2b3c4d5e6f",
  "groundName": "Nilakkal Ground A",
  "date": "2027-04-05",
  "startTime": "08:00",
  "pilgrimName": "Arjun Nair",
  "phoneNumber": "+919876543210",
  "vehicleRegistrationNumbers": ["KL01AB1234", "KL01CD5678", "KL01EF9012"],
  "spacesBooked": 3,
  "salesChannel": "ONLINE",
  "status": "CONFIRMED",
  "cancelledAt": null,
  "remainingSpacesInWindow": 97,
  "createdAt": "2027-03-31T23:59:59Z"
}
```

The same `receiptNumber` is also returned by `GET /api/v1/bookings/{bookingId}` and `POST /api/v1/bookings/{bookingId}/cancel`.

---

## Booking Cancellation API

### Endpoint

```http
POST /api/v1/bookings/{bookingId}/cancel
```

Cancels an existing parking booking and immediately returns its reserved spaces to the parking window.

### Behavior

- **Soft cancellation**: Bookings are marked `status = CANCELLED` with a `cancelledAt` UTC timestamp instead of being deleted. This preserves booking history, keeps `receiptNumber` immutable (preventing sequence gaps for auditors), and keeps `booking_idempotency_keys` intact so late retries of the original booking creation request do not create a duplicate booking.
- **Window start cutoff**: Cancellation is evaluated against the parking window's `date` + `startTime` in UTC (matching `TimeConfig`). If the current time is at or after the window start time (`now >= windowStart`), cancellation is rejected with `409 Conflict` and error code `WINDOW_ALREADY_STARTED`.
- **Concurrency safety**: Cancellation acquires the `PESSIMISTIC_WRITE` lock on the `parking_windows` row first (the same lock order used by booking creation), preventing deadlocks, double-release of spaces, and negative `booked_spaces`.
- **Not found**: Cancelling an unknown `bookingId` returns `404 Not Found` with error code `BOOKING_NOT_FOUND`.

### Repeated cancellation policy (idempotent)

Cancelling a booking that is **already cancelled** is **idempotent** and returns **`200 OK`** with the current `BookingResponse`:

- Spaces are **not** released a second time.
- The original `cancelledAt` timestamp and `receiptNumber` are preserved (not overwritten).
- `remainingSpacesInWindow` reflects the window's **live** remaining capacity.
- Because the booking is already in the terminal `CANCELLED` state, this returns `200 OK` even if the parking window has since started.

This ensures safe client retries over unstable network connections without risking over-releasing window capacity or confusing the pilgrim with an error after a cancellation has already succeeded.

### Response (`200 OK`)

```json
{
  "id": "b1a7e3c2-4f5a-4b6c-8d9e-0f1a2b3c4d5e",
  "receiptNumber": "NLK/2026-27/000001",
  "windowId": "d2c8f4a1-6e7b-4c8d-9e0f-1a2b3c4d5e6f",
  "groundName": "Nilakkal Ground A",
  "date": "2026-12-24",
  "startTime": "08:00",
  "pilgrimName": "Arjun Nair",
  "phoneNumber": "+919876543210",
  "vehicleRegistrationNumbers": ["KL01AB1234", "KL01CD5678", "KL01EF9012"],
  "spacesBooked": 3,
  "salesChannel": "ONLINE",
  "status": "CANCELLED",
  "cancelledAt": "2026-12-23T09:15:00Z",
  "remainingSpacesInWindow": 3,
  "createdAt": "2026-12-23T06:30:00Z"
}
```

---

## Testing

Run the full unit and integration test suite with:

```bash
./mvnw test
```

Key receipt numbering tests:

- **Unit tests (`ReceiptNumberServiceTest`)**:
  - April–March financial year boundaries (`2026-03-31` → `2025-26`, `2026-04-01` → `2026-27`, `2027-03-31` → `2026-27`, `2027-04-01` → `2027-28`, century rollover `2099-04-01` / `2100-03-31` / `2100-04-01`).
  - Zero-padding to 6 digits and non-truncating growth past `999999`.
  - Explicit `groundCode` normalization and validation errors.
  - Deterministic fallback `groundCode` derivation when omitted.
  - Concurrent bootstrap conflict handling and locked sequence increment.
- **Integration tests (`ReceiptNumberIntegrationTest`)**:
  - Booking on `2027-03-31` gets `2026-27`; booking on `2027-04-01` starts `2027-28` at `000001`.
  - Two parking grounds have independent sequences; multiple windows for the same ground share a single continuous sequence.
  - Idempotent retries, `422 IDEMPOTENCY_KEY_REUSED`, `409 INSUFFICIENT_CAPACITY`, and cancellations leave no gaps or duplicates.
  - 50 simultaneous bookings across multiple windows of the same ground receive strictly unique, contiguous numbers `000001`–`000050`.
  - 30 simultaneous bookings across two independent Spring Boot instances sharing the same database receive strictly unique, contiguous numbers `000001`–`000030`.
  - Invalid `groundCode` returns `400 VALIDATION_ERROR`.
