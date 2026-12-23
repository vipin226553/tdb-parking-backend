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
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class NoOverbookingConcurrencyTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void fiftySimultaneousRequestsForCapacityTen_exactTenSucceedAndFortyRejected() throws Exception {
        int totalRequests = 50;
        int capacity = 10;
        String groundName = "P2-Single-" + UUID.randomUUID();
        LocalDate date = LocalDate.now().plusDays(5);

        String windowId = createWindow(groundName, date, "06:00", capacity);
        UUID windowUuid = UUID.fromString(windowId);

        ExecutorService executor = Executors.newFixedThreadPool(totalRequests);
        CountDownLatch readyLatch = new CountDownLatch(totalRequests);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<BookingAttemptResult>> futures = new ArrayList<>(totalRequests);

        try {
            for (int i = 0; i < totalRequests; i++) {
                final int index = i;
                final String channel = (i % 2 == 0) ? "ONLINE" : "GATE_COUNTER";
                String payload = bookingPayload(index, channel);

                futures.add(executor.submit(() -> {
                    readyLatch.countDown();
                    startGate.await();
                    MvcResult result = mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(payload))
                            .andReturn();
                    int statusCode = result.getResponse().getStatus();
                    String code = null;
                    String receiptNumber = null;
                    JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
                    if (statusCode == 201) {
                        receiptNumber = json.get("receiptNumber").asText();
                    } else {
                        code = json.hasNonNull("code") ? json.get("code").asText() : null;
                    }
                    return new BookingAttemptResult(statusCode, code, receiptNumber);
                }));
            }

            assertThat(readyLatch.await(10, TimeUnit.SECONDS)).isTrue();
            startGate.countDown();

            List<BookingAttemptResult> results = new ArrayList<>(totalRequests);
            for (Future<BookingAttemptResult> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }

            long succeeded = results.stream().filter(r -> r.status() == 201).count();
            long rejected = results.stream().filter(r -> r.status() == 409).count();

            assertThat(succeeded).isEqualTo(capacity);
            assertThat(rejected).isEqualTo(totalRequests - capacity);
            assertThat(results.stream().filter(r -> r.status() == 409).map(BookingAttemptResult::errorCode))
                    .allMatch("INSUFFICIENT_CAPACITY"::equals);

            List<String> receipts = results.stream()
                    .filter(r -> r.status() == 201)
                    .map(BookingAttemptResult::receiptNumber)
                    .toList();
            assertContiguousReceipts(jdbcTemplate, windowUuid, receipts, capacity);
        } finally {
            executor.shutdownNow();
        }

        mockMvc.perform(get("/api/v1/parking-windows/{windowId}", windowId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.capacity").value(capacity))
                .andExpect(jsonPath("$.bookedSpaces").value(capacity))
                .andExpect(jsonPath("$.remainingSpaces").value(0));

        assertDatabaseState(jdbcTemplate, windowUuid, capacity);
    }

    @Test
    void twoIndependentAppInstancesAgainstSameDatabase_neverOverbook() throws Exception {
        int totalRequests = 50;
        int capacity = 10;
        String sharedDbUrl = "jdbc:h2:mem:tdb_p2_multi_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE";

        ConfigurableApplicationContext instanceA = startAppInstance(sharedDbUrl);
        ConfigurableApplicationContext instanceB = null;
        ExecutorService executor = Executors.newFixedThreadPool(totalRequests);

        try {
            instanceB = startAppInstance(sharedDbUrl);

            String baseUrlA = baseUrl(instanceA);
            String baseUrlB = baseUrl(instanceB);
            HttpClient httpClient = HttpClient.newHttpClient();

            String groundName = "P2-Multi-" + UUID.randomUUID();
            LocalDate date = LocalDate.now().plusDays(6);
            String createWindowBody = """
                    {
                      "groundName": "%s",
                      "date": "%s",
                      "startTime": "07:00",
                      "capacity": %d
                    }
                    """.formatted(groundName, date, capacity);

            HttpResponse<String> createResponse = httpClient.send(
                    HttpRequest.newBuilder(URI.create(baseUrlA + "/api/v1/parking-windows"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(createWindowBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertThat(createResponse.statusCode()).isEqualTo(201);
            String windowId = objectMapper.readTree(createResponse.body()).get("id").asText();
            UUID windowUuid = UUID.fromString(windowId);

            CountDownLatch readyLatch = new CountDownLatch(totalRequests);
            CountDownLatch startGate = new CountDownLatch(1);
            List<Future<BookingAttemptResult>> futures = new ArrayList<>(totalRequests);

            for (int i = 0; i < totalRequests; i++) {
                final int index = i;
                final boolean useInstanceA = (i % 2 == 0);
                final String targetBaseUrl = useInstanceA ? baseUrlA : baseUrlB;
                final String channel = useInstanceA ? "ONLINE" : "GATE_COUNTER";
                String payload = bookingPayload(index, channel);

                futures.add(executor.submit(() -> {
                    readyLatch.countDown();
                    startGate.await();
                    HttpResponse<String> response = httpClient.send(
                            HttpRequest.newBuilder(URI.create(targetBaseUrl + "/api/v1/parking-windows/" + windowId + "/bookings"))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    String code = null;
                    String receiptNumber = null;
                    JsonNode json = objectMapper.readTree(response.body());
                    if (response.statusCode() == 201) {
                        receiptNumber = json.get("receiptNumber").asText();
                    } else {
                        code = json.hasNonNull("code") ? json.get("code").asText() : null;
                    }
                    return new BookingAttemptResult(response.statusCode(), code, receiptNumber);
                }));
            }

            assertThat(readyLatch.await(10, TimeUnit.SECONDS)).isTrue();
            startGate.countDown();

            List<BookingAttemptResult> results = new ArrayList<>(totalRequests);
            for (Future<BookingAttemptResult> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }

            long succeeded = results.stream().filter(r -> r.status() == 201).count();
            long rejected = results.stream().filter(r -> r.status() == 409).count();

            assertThat(succeeded).isEqualTo(capacity);
            assertThat(rejected).isEqualTo(totalRequests - capacity);
            assertThat(results.stream().filter(r -> r.status() == 409).map(BookingAttemptResult::errorCode))
                    .allMatch("INSUFFICIENT_CAPACITY"::equals);

            for (String url : List.of(baseUrlA, baseUrlB)) {
                HttpResponse<String> windowResponse = httpClient.send(
                        HttpRequest.newBuilder(URI.create(url + "/api/v1/parking-windows/" + windowId))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString()
                );
                assertThat(windowResponse.statusCode()).isEqualTo(200);
                JsonNode windowJson = objectMapper.readTree(windowResponse.body());
                assertThat(windowJson.get("bookedSpaces").asInt()).isEqualTo(capacity);
                assertThat(windowJson.get("remainingSpaces").asInt()).isZero();
            }

            JdbcTemplate sharedJdbc = instanceA.getBean(JdbcTemplate.class);
            assertDatabaseState(sharedJdbc, windowUuid, capacity);
            List<String> receipts = results.stream()
                    .filter(r -> r.status() == 201)
                    .map(BookingAttemptResult::receiptNumber)
                    .toList();
            assertContiguousReceipts(sharedJdbc, windowUuid, receipts, capacity);
        } finally {
            executor.shutdownNow();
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

    private String bookingPayload(int index, String salesChannel) {
        return """
                {
                  "pilgrimName": "Pilgrim %02d",
                  "phoneNumber": "987654%04d",
                  "spacesBooked": 1,
                  "salesChannel": "%s",
                  "vehicleRegistrationNumbers": ["KL01AB%04d"]
                }
                """.formatted(index, index, salesChannel, index);
    }

    private void assertDatabaseState(JdbcTemplate jdbc, UUID windowId, int expectedSold) {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT booked_spaces, version FROM parking_windows WHERE id = ?",
                windowId
        );
        assertThat(((Number) row.get("booked_spaces")).intValue()).isEqualTo(expectedSold);
        assertThat(((Number) row.get("version")).longValue()).isEqualTo(expectedSold);

        Integer bookingCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE window_id = ?",
                Integer.class,
                windowId
        );
        Integer totalSpacesBooked = jdbc.queryForObject(
                "SELECT COALESCE(SUM(spaces_booked), 0) FROM bookings WHERE window_id = ?",
                Integer.class,
                windowId
        );
        assertThat(bookingCount).isEqualTo(expectedSold);
        assertThat(totalSpacesBooked).isEqualTo(expectedSold);
    }

    private void assertContiguousReceipts(JdbcTemplate jdbc, UUID windowId, List<String> receipts, int expectedCount) {
        String groundCode = jdbc.queryForObject(
                "SELECT ground_code FROM parking_windows WHERE id = ?",
                String.class,
                windowId
        );
        LocalDate todayUtc = LocalDate.now(ZoneOffset.UTC);
        int startYear = todayUtc.getMonthValue() >= 4 ? todayUtc.getYear() : todayUtc.getYear() - 1;
        String expectedFy = String.format("%d-%02d", startYear, (startYear + 1) % 100);
        Set<String> expected = IntStream.rangeClosed(1, expectedCount)
                .mapToObj(n -> String.format("%s/%s/%06d", groundCode, expectedFy, n))
                .collect(Collectors.toSet());
        assertThat(receipts).hasSize(expectedCount);
        assertThat(receipts).containsExactlyInAnyOrderElementsOf(expected);

        Long lastValue = jdbc.queryForObject(
                "SELECT last_value FROM receipt_sequences WHERE ground_code = ? AND financial_year = ?",
                Long.class,
                groundCode,
                expectedFy
        );
        assertThat(lastValue).isEqualTo((long) expectedCount);
    }

    private record BookingAttemptResult(int status, String errorCode, String receiptNumber) {
    }
}
