# tdb-parking-backend

## Booking Cancellation API

### Endpoint

```http
POST /api/v1/bookings/{bookingId}/cancel
```

Cancels an existing parking booking and immediately returns its reserved spaces to the parking window.

### Behavior

- **Soft cancellation**: Bookings are marked `status = CANCELLED` with a `cancelledAt` UTC timestamp instead of being deleted. This preserves booking history and keeps `booking_idempotency_keys` intact so late retries of the original booking creation request do not create a duplicate booking.
- **Window start cutoff**: Cancellation is evaluated against the parking window's `date` + `startTime` in UTC (matching `TimeConfig`). If the current time is at or after the window start time (`now >= windowStart`), cancellation is rejected with `409 Conflict` and error code `WINDOW_ALREADY_STARTED`.
- **Concurrency safety**: Cancellation acquires the `PESSIMISTIC_WRITE` lock on the `parking_windows` row first (the same lock order used by booking creation), preventing deadlocks, double-release of spaces, and negative `booked_spaces`.
- **Not found**: Cancelling an unknown `bookingId` returns `404 Not Found` with error code `BOOKING_NOT_FOUND`.

### Repeated cancellation policy (idempotent)

Cancelling a booking that is **already cancelled** is **idempotent** and returns **`200 OK`** with the current `BookingResponse`:

- Spaces are **not** released a second time.
- The original `cancelledAt` timestamp is preserved (not overwritten).
- `remainingSpacesInWindow` reflects the window's **live** remaining capacity.
- Because the booking is already in the terminal `CANCELLED` state, this returns `200 OK` even if the parking window has since started.

This ensures safe client retries over unstable network connections without risking over-releasing window capacity or confusing the pilgrim with an error after a cancellation has already succeeded.

### Response (`200 OK`)

```json
{
  "id": "b1a7e3c2-4f5a-4b6c-8d9e-0f1a2b3c4d5e",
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
