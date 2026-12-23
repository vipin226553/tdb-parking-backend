package com.tdb_parking_backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BookingCancellationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void cancellingThreeSpaceBookingInFullWindow_makesThreeSpacesAvailableAgain() throws Exception {
        String windowId = createWindow("P4-Full-" + UUID.randomUUID(), LocalDate.now(ZoneOffset.UTC).plusDays(5), "08:00", 5);

        String threeSpaceBookingId = createBooking(windowId, "Arjun Nair", "+919876543210", 3, List.of("KL01AB1234", "KL01CD5678", "KL01EF9012"), null);
        createBooking(windowId, "Meera Menon", "9876543211", 2, List.of("KL02AA1111", "KL02BB2222"), null);

        // Window is now full (5/5). A 1-space booking must be rejected.
        mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "pilgrimName": "Late Pilgrim",
                                  "phoneNumber": "9876543212",
                                  "spacesBooked": 1,
                                  "vehicleRegistrationNumbers": ["KL03CC3333"]
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_CAPACITY"));

        // Cancel the 3-space booking -> 3 spaces become available again and receiptNumber is preserved.
        MvcResult cancelResult = mockMvc.perform(post("/api/v1/bookings/{bookingId}/cancel", threeSpaceBookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(threeSpaceBookingId))
                .andExpect(jsonPath("$.receiptNumber").value(org.hamcrest.Matchers.endsWith("/000001")))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelledAt").isNotEmpty())
                .andExpect(jsonPath("$.spacesBooked").value(3))
                .andExpect(jsonPath("$.remainingSpacesInWindow").value(3))
                .andReturn();

        JsonNode cancelJson = objectMapper.readTree(cancelResult.getResponse().getContentAsString());
        String cancelledAt = cancelJson.get("cancelledAt").asText();
        String receiptNumber = cancelJson.get("receiptNumber").asText();

        mockMvc.perform(get("/api/v1/parking-windows/{windowId}", windowId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookedSpaces").value(2))
                .andExpect(jsonPath("$.remainingSpaces").value(3));

        mockMvc.perform(get("/api/v1/bookings/{bookingId}", threeSpaceBookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.receiptNumber").value(receiptNumber))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelledAt").value(cancelledAt));

        // Re-booking those 3 freed spaces must succeed and fill the window again.
        mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "pilgrimName": "Replacement Pilgrim",
                                  "phoneNumber": "9876543213",
                                  "spacesBooked": 3,
                                  "vehicleRegistrationNumbers": ["KL04DD4444"]
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.cancelledAt").isEmpty())
                .andExpect(jsonPath("$.remainingSpacesInWindow").value(0));
    }

    @Test
    void cancellingAlreadyCancelledBooking_isIdempotentAndDoesNotReleaseSpacesAgain() throws Exception {
        String windowId = createWindow("P4-Idempotent-" + UUID.randomUUID(), LocalDate.now(ZoneOffset.UTC).plusDays(6), "09:00", 3);
        String bookingId = createBooking(windowId, "Arjun Nair", "+919876543210", 3, List.of("KL01AB1234"), null);

        MvcResult firstCancel = mockMvc.perform(post("/api/v1/bookings/{bookingId}/cancel", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.remainingSpacesInWindow").value(3))
                .andReturn();
        JsonNode firstCancelJson = objectMapper.readTree(firstCancel.getResponse().getContentAsString());
        String firstCancelledAt = firstCancelJson.get("cancelledAt").asText();
        String firstReceiptNumber = firstCancelJson.get("receiptNumber").asText();

        // Book 2 of the freed spaces so live remaining spaces become 1.
        createBooking(windowId, "Meera Menon", "9876543211", 2, List.of("KL02AA1111"), null);

        // Repeat cancel: returns 200 OK, keeps original cancelledAt and receiptNumber, and does NOT release spaces again.
        mockMvc.perform(post("/api/v1/bookings/{bookingId}/cancel", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(bookingId))
                .andExpect(jsonPath("$.receiptNumber").value(firstReceiptNumber))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelledAt").value(firstCancelledAt))
                .andExpect(jsonPath("$.remainingSpacesInWindow").value(1));

        mockMvc.perform(get("/api/v1/parking-windows/{windowId}", windowId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookedSpaces").value(2))
                .andExpect(jsonPath("$.remainingSpaces").value(1));
    }

    @Test
    void cancellingBookingForStartedWindow_isRejectedWith409() throws Exception {
        String windowId = createWindow("P4-Started-" + UUID.randomUUID(), LocalDate.now(ZoneOffset.UTC).plusDays(1), "10:00", 5);
        String bookingId = createBooking(windowId, "Arjun Nair", "+919876543210", 2, List.of("KL01AB1234"), null);

        // Move the window start into the past (UTC) to simulate a window that has already started.
        jdbcTemplate.update(
                "UPDATE parking_windows SET window_date = ?, start_time = ? WHERE id = ?",
                LocalDate.now(ZoneOffset.UTC).minusDays(1),
                LocalTime.of(8, 0),
                UUID.fromString(windowId)
        );

        MvcResult result = mockMvc.perform(post("/api/v1/bookings/{bookingId}/cancel", bookingId))
                .andExpect(status().isConflict())
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(json.hasNonNull("timestamp")).isTrue();
        assertThat(json.get("status").asInt()).isEqualTo(409);
        assertThat(json.hasNonNull("error")).isTrue();
        assertThat(json.get("code").asText()).isEqualTo("WINDOW_ALREADY_STARTED");
        assertThat(json.get("message").asText()).contains(bookingId);
        assertThat(json.get("fieldErrors").isArray()).isTrue();

        // Booking remains CONFIRMED and spaces remain booked.
        mockMvc.perform(get("/api/v1/bookings/{bookingId}", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.cancelledAt").isEmpty());

        mockMvc.perform(get("/api/v1/parking-windows/{windowId}", windowId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookedSpaces").value(2))
                .andExpect(jsonPath("$.remainingSpaces").value(3));
    }

    @Test
    void cancellingMissingBooking_returns404() throws Exception {
        UUID missingBookingId = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/bookings/{bookingId}/cancel", missingBookingId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.code").value("BOOKING_NOT_FOUND"));
    }

    @Test
    void concurrentCancellationsOfSameBooking_releaseSpacesExactlyOnce() throws Exception {
        int requests = 15;
        String windowId = createWindow("P4-Concurrent-" + UUID.randomUUID(), LocalDate.now(ZoneOffset.UTC).plusDays(10), "07:00", 10);
        String targetBookingId = createBooking(windowId, "Target Pilgrim", "+919876543210", 3, List.of("KL01AB1234"), null);
        createBooking(windowId, "Other Pilgrim", "9876543211", 2, List.of("KL02CD5678"), null);

        ExecutorService executor = Executors.newFixedThreadPool(requests);
        CountDownLatch readyLatch = new CountDownLatch(requests);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<MvcResult>> futures = new ArrayList<>(requests);

        try {
            for (int i = 0; i < requests; i++) {
                futures.add(executor.submit(() -> {
                    readyLatch.countDown();
                    startGate.await();
                    return mockMvc.perform(post("/api/v1/bookings/{bookingId}/cancel", targetBookingId))
                            .andReturn();
                }));
            }

            assertThat(readyLatch.await(10, TimeUnit.SECONDS)).isTrue();
            startGate.countDown();

            List<JsonNode> responses = new ArrayList<>(requests);
            for (Future<MvcResult> future : futures) {
                MvcResult result = future.get(30, TimeUnit.SECONDS);
                assertThat(result.getResponse().getStatus()).isEqualTo(200);
                responses.add(objectMapper.readTree(result.getResponse().getContentAsString()));
            }

            Set<String> cancelledAts = responses.stream()
                    .map(json -> json.get("cancelledAt").asText())
                    .collect(Collectors.toSet());
            assertThat(cancelledAts).hasSize(1);
            assertThat(responses).allMatch(json -> "CANCELLED".equals(json.get("status").asText()));
        } finally {
            executor.shutdownNow();
        }

        mockMvc.perform(get("/api/v1/parking-windows/{windowId}", windowId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookedSpaces").value(2))
                .andExpect(jsonPath("$.remainingSpaces").value(8));
    }

    @Test
    void createBookingRetryAfterCancellation_replaysOriginalBookingWithoutRecreating() throws Exception {
        String windowId = createWindow("P4-RetryAfterCancel-" + UUID.randomUUID(), LocalDate.now(ZoneOffset.UTC).plusDays(9), "08:30", 5);
        String idempotencyKey = "p4-retry-" + UUID.randomUUID();
        String payload = """
                {
                  "pilgrimName": "Arjun Nair",
                  "phoneNumber": "+919876543210",
                  "spacesBooked": 3,
                  "vehicleRegistrationNumbers": ["KL01AB1234"]
                }
                """;

        MvcResult createResult = mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode createdJson = objectMapper.readTree(createResult.getResponse().getContentAsString());
        String bookingId = createdJson.get("id").asText();

        mockMvc.perform(post("/api/v1/bookings/{bookingId}/cancel", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.remainingSpacesInWindow").value(5));

        // Retrying the original create request must still be deduplicated by the preserved idempotency key.
        MvcResult retryResult = mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andReturn();
        assertThat(objectMapper.readTree(retryResult.getResponse().getContentAsString())).isEqualTo(createdJson);

        Integer bookingCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE window_id = ?",
                Integer.class,
                UUID.fromString(windowId)
        );
        Integer bookedSpaces = jdbcTemplate.queryForObject(
                "SELECT booked_spaces FROM parking_windows WHERE id = ?",
                Integer.class,
                UUID.fromString(windowId)
        );
        assertThat(bookingCount).isEqualTo(1);
        assertThat(bookedSpaces).isZero();
    }

    private String createWindow(String groundName, LocalDate date, String startTime, int capacity) throws Exception {
        String payload = """
                {
                  "groundName": "%s",
                  "date": "%s",
                  "startTime": "%s",
                  "capacity": %d
                }
                """.formatted(groundName, date, startTime, capacity);

        MvcResult result = mockMvc.perform(post("/api/v1/parking-windows")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString())
                .get("id")
                .asText();
    }

    private String createBooking(
            String windowId,
            String pilgrimName,
            String phoneNumber,
            int spacesBooked,
            List<String> vehicles,
            String idempotencyKey
    ) throws Exception {
        String vehiclesJson = vehicles.stream()
                .map(v -> "\"" + v + "\"")
                .collect(Collectors.joining(", "));
        String payload = """
                {
                  "pilgrimName": "%s",
                  "phoneNumber": "%s",
                  "spacesBooked": %d,
                  "vehicleRegistrationNumbers": [%s]
                }
                """.formatted(pilgrimName, phoneNumber, spacesBooked, vehiclesJson);

        var request = post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload);
        if (idempotencyKey != null) {
            request = request.header("Idempotency-Key", idempotencyKey);
        }

        MvcResult result = mockMvc.perform(request)
                .andExpect(status().isCreated())
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString())
                .get("id")
                .asText();
    }
}
