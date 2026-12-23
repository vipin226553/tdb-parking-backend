package com.tdb_parking_backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tdb_parking_backend.TdbParkingBackendApplication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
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
class SafeRetriesIdempotencyTest {

    private static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void resentBookingRequest_createsOneBookingAndReturnsExactSameResponse() throws Exception {
        String windowId = createWindow("P3-Retry-" + UUID.randomUUID(), LocalDate.now().plusDays(7), "08:00", 10);
        UUID windowUuid = UUID.fromString(windowId);
        String idempotencyKey = "gate-03-" + UUID.randomUUID();

        String bookingPayload = """
                {
                  "pilgrimName": "Arjun Nair",
                  "phoneNumber": "+919876543210",
                  "salesChannel": "GATE_COUNTER",
                  "vehicleRegistrationNumbers": ["KL01AB1234", "KL01CD5678"]
                }
                """;

        MvcResult firstResult = mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .header(IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingPayload))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotent-Replayed"))
                .andExpect(jsonPath("$.spacesBooked").value(2))
                .andExpect(jsonPath("$.remainingSpacesInWindow").value(8))
                .andReturn();

        String firstBody = firstResult.getResponse().getContentAsString();
        JsonNode firstJson = objectMapper.readTree(firstBody);
        String firstReceipt = firstJson.get("receiptNumber").asText();
        assertThat(firstReceipt).endsWith("/000001");

        // Another booking happens in between, changing live remaining spaces from 8 to 5.
        String otherBookingPayload = """
                {
                  "pilgrimName": "Meera Menon",
                  "phoneNumber": "9876543211",
                  "spacesBooked": 3,
                  "salesChannel": "ONLINE",
                  "vehicleRegistrationNumbers": ["KL02EF9012"]
                }
                """;
        MvcResult otherResult = mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .header(IDEMPOTENCY_KEY_HEADER, "online-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(otherBookingPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.remainingSpacesInWindow").value(5))
                .andReturn();
        String secondReceipt = objectMapper.readTree(otherResult.getResponse().getContentAsString())
                .get("receiptNumber").asText();
        assertThat(secondReceipt).endsWith("/000002");

        // Retry original request: must not create a second booking and must return the exact original result (remainingSpacesInWindow=8, receiptNumber ending in /000001).
        MvcResult retryResult = mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .header(IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingPayload))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andReturn();

        String retryBody = retryResult.getResponse().getContentAsString();
        JsonNode retryJson = objectMapper.readTree(retryBody);

        assertThat(retryJson).isEqualTo(firstJson);
        assertThat(retryJson.get("receiptNumber").asText()).isEqualTo(firstReceipt);
        assertThat(retryJson.get("remainingSpacesInWindow").asInt()).isEqualTo(8);

        assertBookingCountAndBookedSpaces(jdbcTemplate, windowUuid, 2, 5);
        mockMvc.perform(get("/api/v1/parking-windows/{windowId}", windowId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookedSpaces").value(5))
                .andExpect(jsonPath("$.remainingSpaces").value(5));
    }

    @Test
    void reusedIdempotencyKeyWithDifferentPayloadOrWindow_returns422() throws Exception {
        LocalDate date = LocalDate.now().plusDays(8);
        String windowA = createWindow("P3-ConflictA-" + UUID.randomUUID(), date, "09:00", 10);
        String windowB = createWindow("P3-ConflictB-" + UUID.randomUUID(), date, "10:00", 10);
        String idempotencyKey = "gate-conflict-" + UUID.randomUUID();

        String originalPayload = """
                {
                  "pilgrimName": "Arjun Nair",
                  "phoneNumber": "+919876543210",
                  "spacesBooked": 2,
                  "salesChannel": "GATE_COUNTER",
                  "vehicleRegistrationNumbers": ["KL01AB1234"]
                }
                """;

        mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowA)
                        .header(IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(originalPayload))
                .andExpect(status().isCreated());

        // Same key, different spacesBooked
        String modifiedPayload = """
                {
                  "pilgrimName": "Arjun Nair",
                  "phoneNumber": "+919876543210",
                  "spacesBooked": 3,
                  "salesChannel": "GATE_COUNTER",
                  "vehicleRegistrationNumbers": ["KL01AB1234"]
                }
                """;
        mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowA)
                        .header(IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(modifiedPayload))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.status").value(422))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

        // Same key, same body, different windowId
        mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowB)
                        .header(IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(originalPayload))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.status").value(422))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

        assertBookingCountAndBookedSpaces(jdbcTemplate, UUID.fromString(windowA), 1, 2);
        assertBookingCountAndBookedSpaces(jdbcTemplate, UUID.fromString(windowB), 0, 0);
    }

    @Test
    void invalidIdempotencyKeyHeader_returns400ValidationError() throws Exception {
        String windowId = createWindow("P3-InvalidKey-" + UUID.randomUUID(), LocalDate.now().plusDays(9), "11:00", 5);
        String payload = """
                {
                  "pilgrimName": "Arjun Nair",
                  "phoneNumber": "+919876543210",
                  "vehicleRegistrationNumbers": ["KL01AB1234"]
                }
                """;

        mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .header(IDEMPOTENCY_KEY_HEADER, "   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value(IDEMPOTENCY_KEY_HEADER));
    }

    @Test
    void tenSimultaneousRetriesWithSameKey_createExactlyOneBookingAndReturnSameResult() throws Exception {
        int retries = 10;
        String windowId = createWindow("P3-ConcurrentRetry-" + UUID.randomUUID(), LocalDate.now().plusDays(10), "06:30", 10);
        UUID windowUuid = UUID.fromString(windowId);
        String idempotencyKey = "gate-storm-" + UUID.randomUUID();

        String payload = """
                {
                  "pilgrimName": "Storm Pilgrim",
                  "phoneNumber": "9876543299",
                  "spacesBooked": 2,
                  "salesChannel": "GATE_COUNTER",
                  "vehicleRegistrationNumbers": ["KL09ZZ9999"]
                }
                """;

        ExecutorService executor = Executors.newFixedThreadPool(retries);
        CountDownLatch readyLatch = new CountDownLatch(retries);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<MvcResult>> futures = new ArrayList<>(retries);

        try {
            for (int i = 0; i < retries; i++) {
                futures.add(executor.submit(() -> {
                    readyLatch.countDown();
                    startGate.await();
                    return mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                                    .header(IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(payload))
                            .andReturn();
                }));
            }

            assertThat(readyLatch.await(10, TimeUnit.SECONDS)).isTrue();
            startGate.countDown();

            List<JsonNode> responses = new ArrayList<>(retries);
            for (Future<MvcResult> future : futures) {
                MvcResult result = future.get(30, TimeUnit.SECONDS);
                assertThat(result.getResponse().getStatus()).isEqualTo(201);
                responses.add(objectMapper.readTree(result.getResponse().getContentAsString()));
            }

            Set<String> bookingIds = responses.stream()
                    .map(json -> json.get("id").asText())
                    .collect(Collectors.toSet());
            Set<String> receiptNumbers = responses.stream()
                    .map(json -> json.get("receiptNumber").asText())
                    .collect(Collectors.toSet());
            assertThat(bookingIds).hasSize(1);
            assertThat(receiptNumbers).hasSize(1);
            assertThat(receiptNumbers.iterator().next()).endsWith("/000001");
            assertThat(responses).allMatch(json -> json.equals(responses.get(0)));
            assertThat(responses.get(0).get("remainingSpacesInWindow").asInt()).isEqualTo(8);
        } finally {
            executor.shutdownNow();
        }

        assertBookingCountAndBookedSpaces(jdbcTemplate, windowUuid, 1, 2);
    }

    @Test
    void concurrentCrossWindowSameKey_createsOneBookingAndRejectsOtherWith422() throws Exception {
        LocalDate date = LocalDate.now().plusDays(11);
        String windowA = createWindow("P3-CrossA-" + UUID.randomUUID(), date, "07:00", 5);
        String windowB = createWindow("P3-CrossB-" + UUID.randomUUID(), date, "08:00", 5);
        String sharedKey = "gate-cross-" + UUID.randomUUID();
        String payload = """
                {
                  "pilgrimName": "Cross Pilgrim",
                  "phoneNumber": "9876543255",
                  "spacesBooked": 1,
                  "salesChannel": "GATE_COUNTER",
                  "vehicleRegistrationNumbers": ["KL05CC5555"]
                }
                """;

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch readyLatch = new CountDownLatch(2);
        CountDownLatch startGate = new CountDownLatch(1);
        try {
            Future<Integer> first = executor.submit(() -> {
                readyLatch.countDown();
                startGate.await();
                return mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowA)
                                .header(IDEMPOTENCY_KEY_HEADER, sharedKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(payload))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });
            Future<Integer> second = executor.submit(() -> {
                readyLatch.countDown();
                startGate.await();
                return mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowB)
                                .header(IDEMPOTENCY_KEY_HEADER, sharedKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(payload))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });

            assertThat(readyLatch.await(10, TimeUnit.SECONDS)).isTrue();
            startGate.countDown();

            List<Integer> statuses = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            assertThat(statuses).containsExactlyInAnyOrder(201, 422);
        } finally {
            executor.shutdownNow();
        }

        int totalBooked = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE window_id IN (?, ?)",
                Integer.class,
                UUID.fromString(windowA),
                UUID.fromString(windowB)
        );
        assertThat(totalBooked).isEqualTo(1);

        String winningReceipt = jdbcTemplate.queryForObject(
                "SELECT receipt_number FROM bookings WHERE window_id IN (?, ?)",
                String.class,
                UUID.fromString(windowA),
                UUID.fromString(windowB)
        );
        assertThat(winningReceipt).endsWith("/000001");

        String losingWindowId = jdbcTemplate.queryForObject(
                "SELECT id FROM parking_windows WHERE id IN (?, ?) AND booked_spaces = 0",
                String.class,
                UUID.fromString(windowA),
                UUID.fromString(windowB)
        );
        String losingGroundCode = jdbcTemplate.queryForObject(
                "SELECT ground_code FROM parking_windows WHERE id = ?",
                String.class,
                UUID.fromString(losingWindowId)
        );
        Long losingLastValue = jdbcTemplate.queryForObject(
                "SELECT last_value FROM receipt_sequences WHERE ground_code = ?",
                Long.class,
                losingGroundCode
        );
        assertThat(losingLastValue).isZero();
    }

    @Test
    void retryAcrossTwoAppInstancesSharingSameDatabase_returnsSameBookingWithoutDuplication() throws Exception {
        String sharedDbUrl = "jdbc:h2:mem:tdb_p3_multi_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE";

        ConfigurableApplicationContext instanceA = startAppInstance(sharedDbUrl);
        ConfigurableApplicationContext instanceB = null;
        try {
            instanceB = startAppInstance(sharedDbUrl);
            String baseUrlA = baseUrl(instanceA);
            String baseUrlB = baseUrl(instanceB);
            HttpClient httpClient = HttpClient.newHttpClient();

            String createWindowBody = """
                    {
                      "groundName": "P3-Multi-%s",
                      "date": "%s",
                      "startTime": "07:30",
                      "capacity": 10
                    }
                    """.formatted(UUID.randomUUID(), LocalDate.now().plusDays(12));

            HttpResponse<String> windowResponse = httpClient.send(
                    HttpRequest.newBuilder(URI.create(baseUrlA + "/api/v1/parking-windows"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(createWindowBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertThat(windowResponse.statusCode()).isEqualTo(201);
            String windowId = objectMapper.readTree(windowResponse.body()).get("id").asText();

            String idempotencyKey = "gate-multi-" + UUID.randomUUID();
            String bookingPayload = """
                    {
                      "pilgrimName": "Hill Gate Pilgrim",
                      "phoneNumber": "+919876543288",
                      "spacesBooked": 3,
                      "salesChannel": "GATE_COUNTER",
                      "vehicleRegistrationNumbers": ["KL07HH7777"]
                    }
                    """;

            HttpResponse<String> first = httpClient.send(
                    HttpRequest.newBuilder(URI.create(baseUrlA + "/api/v1/parking-windows/" + windowId + "/bookings"))
                            .header("Content-Type", "application/json")
                            .header(IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                            .POST(HttpRequest.BodyPublishers.ofString(bookingPayload))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            HttpResponse<String> retryOnB = httpClient.send(
                    HttpRequest.newBuilder(URI.create(baseUrlB + "/api/v1/parking-windows/" + windowId + "/bookings"))
                            .header("Content-Type", "application/json")
                            .header(IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                            .POST(HttpRequest.BodyPublishers.ofString(bookingPayload))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );

            assertThat(first.statusCode()).isEqualTo(201);
            assertThat(retryOnB.statusCode()).isEqualTo(201);
            assertThat(retryOnB.headers().firstValue("Idempotent-Replayed")).contains("true");
            assertThat(objectMapper.readTree(retryOnB.body())).isEqualTo(objectMapper.readTree(first.body()));

            JdbcTemplate sharedJdbc = instanceA.getBean(JdbcTemplate.class);
            assertBookingCountAndBookedSpaces(sharedJdbc, UUID.fromString(windowId), 1, 3);
        } finally {
            if (instanceB != null) {
                instanceB.close();
            }
            instanceA.close();
        }
    }

    private ConfigurableApplicationContext startAppInstance(String jdbcUrl) {
        return new SpringApplicationBuilder(TdbParkingBackendApplication.class)
                .run(
                        "--spring.profiles.active=test",
                        "--server.port=0",
                        "--spring.datasource.driver-class-name=org.h2.Driver",
                        "--spring.datasource.url=" + jdbcUrl,
                        "--spring.datasource.username=sa",
                        "--spring.datasource.password=",
                        "--spring.main.banner-mode=off"
                );
    }

    private String baseUrl(ConfigurableApplicationContext context) {
        ServletWebServerApplicationContext webContext = (ServletWebServerApplicationContext) context;
        int port = webContext.getWebServer().getPort();
        String contextPath = webContext.getServletContext().getContextPath();
        return "http://localhost:" + port + contextPath;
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

    private void assertBookingCountAndBookedSpaces(
            JdbcTemplate jdbc,
            UUID windowId,
            int expectedBookings,
            int expectedSpaces
    ) {
        Integer bookingCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE window_id = ?",
                Integer.class,
                windowId
        );
        Integer bookedSpaces = jdbc.queryForObject(
                "SELECT booked_spaces FROM parking_windows WHERE id = ?",
                Integer.class,
                windowId
        );
        assertThat(bookingCount).isEqualTo(expectedBookings);
        assertThat(bookedSpaces).isEqualTo(expectedSpaces);
    }
}
