# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.1.4] - 2026-12-23

### Added
- **P5 – Sequential Receipt Numbers**
  - Added gap-free receipt numbers in the format `{GROUND_CODE}/{FINANCIAL_YEAR}/{SEQUENCE}` (for example `NLK/2026-27/000312`) using an April-to-March financial year derived from booking creation time (`Clock` timezone, UTC by default).
  - Added optional `groundCode` on `CreateParkingWindowRequest` (normalized uppercase `^[A-Z0-9]{2,10}$`, with deterministic fallback derived from `groundName` when omitted) and exposed `groundCode` on `ParkingWindowResponse`.
  - Exposed immutable `receiptNumber` on `Booking` and `BookingResponse`.
  - Added Liquibase changelog `005-add-receipt-number.sql` (`tdb:007`, `tdb:008`, `tdb:009`) adding `parking_windows.ground_code`, creating transactional counter table `receipt_sequences`, and adding unique `bookings.receipt_number`.
  - Added `ReceiptSequence`, `ReceiptSequenceId`, `ReceiptSequenceRepository`, `ReceiptSequenceBootstrapService`, and `ReceiptNumberService` with pre-transaction bootstrap and hierarchical pessimistic row locking (`parking_windows` → `receipt_sequences`).
  - Added unit tests in `ReceiptNumberServiceTest` and integration tests in `ReceiptNumberIntegrationTest`, and updated `BookingServiceTest` and `ParkingWindowServiceTest`.
  - Documented receipt number format, financial year boundaries, gap-free concurrency design, schema migration, API examples, and test coverage in `README.md`.

## [0.1.3] - 2026-12-23

### Added
- **P4 – Cancellation**
  - Added `POST /api/v1/bookings/{bookingId}/cancel` to cancel a booking and release its spaces back to the parking window.
  - Added `BookingStatus` (`CONFIRMED`, `CANCELLED`) and `cancelledAt` fields on `Booking` and `BookingResponse`.
  - Added Liquibase changelog `004-add-booking-status.sql` (`tdb:006-add-booking-status`) adding `status`, `cancelled_at`, and consistency CHECK constraints to `bookings`.
  - Added `ParkingWindow.releaseSpaces(...)` and `ParkingWindow.hasStarted(...)` helpers.
  - Added `ErrorCode.WINDOW_ALREADY_STARTED` and `BookingCancellationNotAllowedException` (`409 Conflict`) to reject cancellation once a window has started (`now >= windowStart` in UTC).
  - Documented idempotent repeated cancellation (`200 OK`, no-op, preserving original `cancelledAt` and live `remainingSpacesInWindow`) in `README.md` and `BookingService.cancelBooking`.
  - Added unit tests in `BookingServiceTest` and integration tests in `BookingCancellationIntegrationTest` (including full-window space release, repeated cancellation idempotency, started-window rejection, concurrent cancellations, and create-retry idempotency after cancellation).

## [0.1.2] - 2026-12-23

### Added
- **P3 – Safe Retries**
- Added an idempotency key to identify unique booking requests.
- Added a database unique constraint to prevent duplicate bookings.
- Repeated requests with the same idempotency key return the original booking response.
- Improved booking reliability in environments with unstable network connectivity.

## [0.1.1] - 2026-12-23

### Added
- **P2 – No Overbooking**
  - Added `SalesChannel` enum (`ONLINE`, `GATE_COUNTER`) and optional `salesChannel` field on `CreateBookingRequest` (defaults to `ONLINE`).
  - Added Liquibase changelog `002-add-booking-sales-channel.sql` (`tdb:004-add-booking-sales-channel`) adding `sales_channel` with `CHECK (sales_channel IN ('ONLINE', 'GATE_COUNTER'))` to `bookings`.
  - Exposed `salesChannel` on `BookingResponse` and `version` on `ParkingWindowResponse`.
  - Added `jakarta.persistence.lock.timeout` (`5000` ms) query hint on `ParkingWindowRepository.findByIdForUpdate`.
  - Added `ErrorCode.CONCURRENT_MODIFICATION` and mapped optimistic/pessimistic locking and lock timeout exceptions to `409 Conflict` in `GlobalExceptionHandler`.
  - Added `NoOverbookingConcurrencyTest` verifying:
    - 50 simultaneous booking requests (1 space each, mixing `ONLINE` and `GATE_COUNTER`) against a capacity-10 window result in exactly 10 `201 Created`, 40 `409 Conflict` (`INSUFFICIENT_CAPACITY`), and 10 spaces sold in the database.
    - Two independent Spring Boot app instances against the same database never overbook under 50 simultaneous HTTP requests.
  - Added Maven Wrapper configuration (`.mvn/wrapper/maven-wrapper.properties`) for Apache Maven `3.9.11`.

### Changed
- Updated `BookingServiceTest` to verify default `ONLINE` and explicit `GATE_COUNTER` sales channels.

## [0.1.0] - 2026-12-23

### Added
- **P1 – Parking Booking API**
  - Added REST endpoints under `/api/v1` to create/fetch parking windows and create/fetch bookings.
  - Added Liquibase changelog `001-create-parking-table.sql` creating `parking_windows` (including `booked_spaces`, `version`, and capacity range check constraint), `bookings`, and `booking_vehicles` tables with constraints and indexes.
  - Added pessimistic write locking (`SELECT ... FOR UPDATE`) on `parking_windows` rows and optimistic locking (`@Version` on `ParkingWindow`).
  - Added consistent `ApiErrorResponse` handling via `GlobalExceptionHandler` and `ApiErrorController`.
  - Added unit and integration tests for capacity calculation, overbooking rejection, concurrency, and error responses.
