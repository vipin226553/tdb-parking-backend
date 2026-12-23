package com.tdb_parking_backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ParkingBookingIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void bookingThreeSpacesInCapacityTenLeavesSevenRemaining_andRejectsOverbooking() throws Exception {
        String groundName = "Ground-" + UUID.randomUUID();
        LocalDate date = LocalDate.now().plusDays(2);
        String windowId = createWindow(groundName, date, "08:00", 10);

        String bookingPayload = """
                {
                  "pilgrimName": "Arjun Nair",
                  "phoneNumber": "+919876543210",
                  "vehicleRegistrationNumbers": ["kl01ab1234", "KL01CD5678", "KL01EF9012"]
                }
                """;

        MvcResult bookingResult = mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.windowId").value(windowId))
                .andExpect(jsonPath("$.groundName").value(groundName))
                .andExpect(jsonPath("$.date").value(date.toString()))
                .andExpect(jsonPath("$.startTime").value("08:00"))
                .andExpect(jsonPath("$.pilgrimName").value("Arjun Nair"))
                .andExpect(jsonPath("$.phoneNumber").value("+919876543210"))
                .andExpect(jsonPath("$.spacesBooked").value(3))
                .andExpect(jsonPath("$.remainingSpacesInWindow").value(7))
                .andExpect(jsonPath("$.vehicleRegistrationNumbers[0]").value("KL01AB1234"))
                .andExpect(jsonPath("$.vehicleRegistrationNumbers[1]").value("KL01CD5678"))
                .andExpect(jsonPath("$.vehicleRegistrationNumbers[2]").value("KL01EF9012"))
                .andReturn();

        JsonNode createdBooking = objectMapper.readTree(bookingResult.getResponse().getContentAsString());
        String bookingId = createdBooking.get("id").asText();
        String receiptNumber = createdBooking.get("receiptNumber").asText();
        assertThat(receiptNumber).matches("^[A-Z0-9]{2,10}/[0-9]{4}-[0-9]{2}/000001$");

        mockMvc.perform(get("/api/v1/parking-windows/{windowId}", windowId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(windowId))
                .andExpect(jsonPath("$.capacity").value(10))
                .andExpect(jsonPath("$.bookedSpaces").value(3))
                .andExpect(jsonPath("$.remainingSpaces").value(7));

        mockMvc.perform(get("/api/v1/bookings/{bookingId}", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(bookingId))
                .andExpect(jsonPath("$.receiptNumber").value(receiptNumber))
                .andExpect(jsonPath("$.pilgrimName").value("Arjun Nair"))
                .andExpect(jsonPath("$.spacesBooked").value(3))
                .andExpect(jsonPath("$.remainingSpacesInWindow").value(7));

        String overbookingPayload = """
                {
                  "pilgrimName": "Meera Menon",
                  "phoneNumber": "9876543211",
                  "spacesBooked": 8,
                  "vehicleRegistrationNumbers": ["KL02AA1111"]
                }
                """;

        MvcResult overbookingResult = mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(overbookingPayload))
                .andExpect(status().isConflict())
                .andReturn();
        assertConsistentErrorSchema(overbookingResult, 409, "INSUFFICIENT_CAPACITY");

        mockMvc.perform(get("/api/v1/parking-windows/{windowId}", windowId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookedSpaces").value(3))
                .andExpect(jsonPath("$.remainingSpaces").value(7));
    }

    @Test
    void concurrentBookingsDoNotOversellWindow() throws Exception {
        String groundName = "Concurrent-" + UUID.randomUUID();
        LocalDate date = LocalDate.now().plusDays(3);
        String windowId = createWindow(groundName, date, "09:30", 10);

        String payloadTemplate = """
                {
                  "pilgrimName": "%s",
                  "phoneNumber": "%s",
                  "spacesBooked": 6,
                  "vehicleRegistrationNumbers": ["%s"]
                }
                """;

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch startGate = new CountDownLatch(1);
        try {
            Future<Integer> first = executor.submit(() -> {
                startGate.await();
                return mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(payloadTemplate.formatted("Pilgrim One", "9876543201", "KL01AA0001")))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });
            Future<Integer> second = executor.submit(() -> {
                startGate.await();
                return mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(payloadTemplate.formatted("Pilgrim Two", "9876543202", "KL01AA0002")))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });

            startGate.countDown();
            List<Integer> statuses = List.of(
                    first.get(10, TimeUnit.SECONDS),
                    second.get(10, TimeUnit.SECONDS)
            );
            assertThat(statuses).containsExactlyInAnyOrder(201, 409);
        } finally {
            executor.shutdownNow();
        }

        mockMvc.perform(get("/api/v1/parking-windows/{windowId}", windowId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookedSpaces").value(6))
                .andExpect(jsonPath("$.remainingSpaces").value(4));
    }

    @Test
    void invalidInputsAndHttpErrorsReturnConsistentErrorFormat() throws Exception {
        LocalDate futureDate = LocalDate.now().plusDays(4);
        String groundName = "Validation-" + UUID.randomUUID();
        String windowId = createWindow(groundName, futureDate, "10:00", 5);

        // 1. Duplicate parking window -> 409 WINDOW_ALREADY_EXISTS
        MvcResult duplicateResult = mockMvc.perform(post("/api/v1/parking-windows")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "groundName": "%s",
                                  "date": "%s",
                                  "startTime": "10:00",
                                  "capacity": 5
                                }
                                """.formatted(groundName, futureDate)))
                .andExpect(status().isConflict())
                .andReturn();
        assertConsistentErrorSchema(duplicateResult, 409, "WINDOW_ALREADY_EXISTS");

        // 2. Bean validation failure -> 400 VALIDATION_ERROR with fieldErrors
        MvcResult invalidWindowResult = mockMvc.perform(post("/api/v1/parking-windows")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "groundName": "   ",
                                  "date": "%s",
                                  "startTime": "10:00",
                                  "capacity": 0
                                }
                                """.formatted(futureDate)))
                .andExpect(status().isBadRequest())
                .andReturn();
        JsonNode invalidWindowJson = assertConsistentErrorSchema(invalidWindowResult, 400, "VALIDATION_ERROR");
        assertThat(invalidWindowJson.get("fieldErrors")).hasSize(2);

        // 3. Past date -> 400 VALIDATION_ERROR
        MvcResult pastDateResult = mockMvc.perform(post("/api/v1/parking-windows")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "groundName": "Past Ground",
                                  "date": "%s",
                                  "startTime": "10:00",
                                  "capacity": 5
                                }
                                """.formatted(LocalDate.now().minusDays(1))))
                .andExpect(status().isBadRequest())
                .andReturn();
        JsonNode pastDateJson = assertConsistentErrorSchema(pastDateResult, 400, "VALIDATION_ERROR");
        assertThat(pastDateJson.get("fieldErrors").get(0).get("field").asText()).isEqualTo("date");

        // 4. Invalid booking fields (bad phone, empty vehicles) -> 400 VALIDATION_ERROR
        MvcResult invalidBookingResult = mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "pilgrimName": "A",
                                  "phoneNumber": "abc",
                                  "vehicleRegistrationNumbers": []
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andReturn();
        JsonNode invalidBookingJson = assertConsistentErrorSchema(invalidBookingResult, 400, "VALIDATION_ERROR");
        assertThat(invalidBookingJson.get("fieldErrors").size()).isGreaterThanOrEqualTo(3);

        // 5. Malformed JSON -> 400 MALFORMED_JSON
        MvcResult malformedJsonResult = mockMvc.perform(post("/api/v1/parking-windows")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-valid-json"))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertConsistentErrorSchema(malformedJsonResult, 400, "MALFORMED_JSON");

        // 6. Malformed UUID path variable -> 400 INVALID_PARAMETER_TYPE
        MvcResult badUuidResult = mockMvc.perform(get("/api/v1/parking-windows/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertConsistentErrorSchema(badUuidResult, 400, "INVALID_PARAMETER_TYPE");

        // 7. Missing window -> 404 WINDOW_NOT_FOUND
        MvcResult missingWindowResult = mockMvc.perform(get("/api/v1/parking-windows/{windowId}", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andReturn();
        assertConsistentErrorSchema(missingWindowResult, 404, "WINDOW_NOT_FOUND");

        // 8. Missing booking -> 404 BOOKING_NOT_FOUND
        MvcResult missingBookingResult = mockMvc.perform(get("/api/v1/bookings/{bookingId}", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andReturn();
        assertConsistentErrorSchema(missingBookingResult, 404, "BOOKING_NOT_FOUND");

        // 9. Unknown endpoint -> 404 RESOURCE_NOT_FOUND
        MvcResult unknownRouteResult = mockMvc.perform(get("/api/v1/does-not-exist"))
                .andExpect(status().isNotFound())
                .andReturn();
        assertConsistentErrorSchema(unknownRouteResult, 404, "RESOURCE_NOT_FOUND");

        // 10. Unsupported HTTP method -> 405 METHOD_NOT_ALLOWED
        MvcResult methodNotAllowedResult = mockMvc.perform(delete("/api/v1/parking-windows/{windowId}", windowId))
                .andExpect(status().isMethodNotAllowed())
                .andReturn();
        assertConsistentErrorSchema(methodNotAllowedResult, 405, "METHOD_NOT_ALLOWED");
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
                .andExpect(jsonPath("$.groundName").value(groundName))
                .andExpect(jsonPath("$.groundCode").isNotEmpty())
                .andExpect(jsonPath("$.capacity").value(capacity))
                .andExpect(jsonPath("$.bookedSpaces").value(0))
                .andExpect(jsonPath("$.remainingSpaces").value(capacity))
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString())
                .get("id")
                .asText();
    }

    private JsonNode assertConsistentErrorSchema(MvcResult result, int expectedStatus, String expectedCode) throws Exception {
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(json.hasNonNull("timestamp")).isTrue();
        assertThat(json.get("status").asInt()).isEqualTo(expectedStatus);
        assertThat(json.hasNonNull("error")).isTrue();
        assertThat(json.get("code").asText()).isEqualTo(expectedCode);
        assertThat(json.hasNonNull("message")).isTrue();
        assertThat(json.has("fieldErrors")).isTrue();
        assertThat(json.get("fieldErrors").isArray()).isTrue();
        return json;
    }
}
