package com.tdb_parking_backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tdb_parking_backend.TdbParkingBackendApplication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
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
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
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
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReceiptNumberIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private Clock clock;

    @BeforeEach
    void resetClock() {
        setUtcInstant(Instant.parse("2027-03-31T10:00:00Z"));
    }

    private void setUtcInstant(Instant instant) {
        when(clock.instant()).thenReturn(instant);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
    }

    @Test
    void march31Gets2026_27AndApril1Starts2027_28At000001() throws Exception {
        String code = "FY" + randomCodeSuffix(4);

        // 31 March 2027 -> FY 2026-27
        setUtcInstant(Instant.parse("2027-03-31T23:59:59Z"));
        String marchWindowId = createWindow("Nilakkal FY-" + code, code.toLowerCase(), LocalDate.of(2027, 4, 5), "08:00", 10);

        String marchReceipt1 = createBookingAndReturnReceipt(marchWindowId, 1, "KL01AA0001", null);
        String marchReceipt2 = createBookingAndReturnReceipt(marchWindowId, 2, "KL01AA0002", null);

        assertThat(marchReceipt1).isEqualTo(code + "/2026-27/000001");
        assertThat(marchReceipt2).isEqualTo(code + "/2026-27/000002");

        // 1 April 2027 -> FY 2027-28 resets sequence to 000001
        setUtcInstant(Instant.parse("2027-04-01T00:00:00Z"));
        String aprilWindowId = createWindow("Nilakkal FY2-" + code, code, LocalDate.of(2027, 4, 6), "08:00", 10);

        String aprilReceipt1 = createBookingAndReturnReceipt(aprilWindowId, 3, "KL01AA0003", null);
        String aprilReceipt2 = createBookingAndReturnReceipt(aprilWindowId, 4, "KL01AA0004", null);

        assertThat(aprilReceipt1).isEqualTo(code + "/2027-28/000001");
        assertThat(aprilReceipt2).isEqualTo(code + "/2027-28/000002");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT last_value FROM receipt_sequences WHERE ground_code = ? AND financial_year = ?",
                Long.class, code, "2026-27")).isEqualTo(2L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT last_value FROM receipt_sequences WHERE ground_code = ? AND financial_year = ?",
                Long.class, code, "2027-28")).isEqualTo(2L);
    }

    @Test
    void twoParkingGroundsHaveIndependentSequences_andMultipleWindowsSameGroundShareSequence() throws Exception {
        String suffix = randomCodeSuffix(4);
        String codeA = "NL" + suffix;
        String codeB = "PM" + suffix;

        String groundAWindow1 = createWindow("Nilakkal Morning " + suffix, codeA, LocalDate.of(2027, 4, 2), "06:00", 10);
        String groundAWindow2 = createWindow("Nilakkal Evening " + suffix, codeA, LocalDate.of(2027, 4, 2), "14:00", 10);
        String groundBWindow = createWindow("Pamba Ground " + suffix, codeB, LocalDate.of(2027, 4, 2), "06:00", 10);

        assertThat(createBookingAndReturnReceipt(groundAWindow1, 1, "KL01AA0001", null))
                .isEqualTo(codeA + "/2026-27/000001");
        assertThat(createBookingAndReturnReceipt(groundBWindow, 2, "KL01AA0002", null))
                .isEqualTo(codeB + "/2026-27/000001");
        assertThat(createBookingAndReturnReceipt(groundAWindow2, 3, "KL01AA0003", null))
                .isEqualTo(codeA + "/2026-27/000002");
        assertThat(createBookingAndReturnReceipt(groundBWindow, 4, "KL01AA0004", null))
                .isEqualTo(codeB + "/2026-27/000002");
        assertThat(createBookingAndReturnReceipt(groundAWindow1, 5, "KL01AA0005", null))
                .isEqualTo(codeA + "/2026-27/000003");
    }

    @Test
    void failedBookingsRetriesAndCancellationsLeaveNoGapsOrDuplicates() throws Exception {
        String code = "GP" + randomCodeSuffix(4);
        String windowId = createWindow("GapTest " + code, code, LocalDate.of(2027, 4, 10), "09:00", 3);
        String retryKey = "p5-retry-" + UUID.randomUUID();

        String bookingPayload = bookingPayload(1, 2, "KL01AA0001");
        MvcResult firstResult = mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .header("Idempotency-Key", retryKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.receiptNumber").value(code + "/2026-27/000001"))
                .andReturn();
        String firstBookingId = objectMapper.readTree(firstResult.getResponse().getContentAsString())
                .get("id").asText();

        // Retry with same Idempotency-Key returns the exact same receipt number and consumes no sequence.
        mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .header("Idempotency-Key", retryKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingPayload))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.receiptNumber").value(code + "/2026-27/000001"));

        // Reused Idempotency-Key with different payload -> 422, consumes no sequence.
        mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .header("Idempotency-Key", retryKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingPayload(1, 1, "KL01AA0001")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

        // Insufficient capacity -> 409, consumes no sequence.
        mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingPayload(2, 2, "KL01AA0002")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_CAPACITY"));

        // Cancel booking 1 -> retains receipt 000001 even across repeat cancel; next booking MUST get 000002 (no reuse, no gap).
        mockMvc.perform(post("/api/v1/bookings/{bookingId}/cancel", firstBookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.receiptNumber").value(code + "/2026-27/000001"));

        mockMvc.perform(post("/api/v1/bookings/{bookingId}/cancel", firstBookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.receiptNumber").value(code + "/2026-27/000001"));

        mockMvc.perform(get("/api/v1/bookings/{bookingId}", firstBookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.receiptNumber").value(code + "/2026-27/000001"));

        String nextReceipt = createBookingAndReturnReceipt(windowId, 3, "KL01AA0003", null);
        assertThat(nextReceipt).isEqualTo(code + "/2026-27/000002");

        Integer lastValue = jdbcTemplate.queryForObject(
                "SELECT last_value FROM receipt_sequences WHERE ground_code = ? AND financial_year = ?",
                Integer.class,
                code,
                "2026-27"
        );
        assertThat(lastValue).isEqualTo(2);
    }

    @Test
    void simultaneousBookingsForSameGroundAcrossMultipleWindows_getUniqueContiguousNumbers() throws Exception {
        int totalBookings = 50;
        String code = "CN" + randomCodeSuffix(4);

        // Two separate windows belonging to the SAME parking ground (same groundCode).
        String windowMorning = createWindow("Concurrent Morning " + code, code, LocalDate.of(2027, 4, 15), "06:00", 100);
        String windowEvening = createWindow("Concurrent Evening " + code, code, LocalDate.of(2027, 4, 15), "14:00", 100);

        ExecutorService executor = Executors.newFixedThreadPool(totalBookings);
        CountDownLatch readyLatch = new CountDownLatch(totalBookings);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>(totalBookings);

        try {
            for (int i = 0; i < totalBookings; i++) {
                final int index = i;
                final String targetWindowId = (i % 2 == 0) ? windowMorning : windowEvening;
                String payload = bookingPayload(index, 1, String.format("KL01AB%04d", index));

                futures.add(executor.submit(() -> {
                    readyLatch.countDown();
                    startGate.await();
                    MvcResult result = mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", targetWindowId)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(payload))
                            .andReturn();
                    assertThat(result.getResponse().getStatus()).isEqualTo(201);
                    return objectMapper.readTree(result.getResponse().getContentAsString())
                            .get("receiptNumber")
                            .asText();
                }));
            }

            assertThat(readyLatch.await(10, TimeUnit.SECONDS)).isTrue();
            startGate.countDown();

            List<String> receiptNumbers = new ArrayList<>(totalBookings);
            for (Future<String> future : futures) {
                receiptNumbers.add(future.get(30, TimeUnit.SECONDS));
            }

            Set<String> expected = IntStream.rangeClosed(1, totalBookings)
                    .mapToObj(n -> String.format("%s/2026-27/%06d", code, n))
                    .collect(Collectors.toSet());

            assertThat(receiptNumbers).hasSize(totalBookings);
            assertThat(receiptNumbers).containsExactlyInAnyOrderElementsOf(expected);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT last_value FROM receipt_sequences WHERE ground_code = ? AND financial_year = ?",
                    Long.class, code, "2026-27")).isEqualTo((long) totalBookings);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void twoIndependentAppInstancesSharingDatabase_assignUniqueContiguousReceiptNumbers() throws Exception {
        int totalBookings = 30;
        String sharedDbUrl = "jdbc:h2:mem:tdb_p5_multi_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE";

        ConfigurableApplicationContext instanceA = startAppInstance(sharedDbUrl);
        ConfigurableApplicationContext instanceB = null;
        ExecutorService executor = Executors.newFixedThreadPool(totalBookings);

        try {
            instanceB = startAppInstance(sharedDbUrl);
            String baseUrlA = baseUrl(instanceA);
            String baseUrlB = baseUrl(instanceB);
            HttpClient httpClient = HttpClient.newHttpClient();

            String code = "MI" + randomCodeSuffix(4);
            LocalDate windowDate = LocalDate.now(ZoneOffset.UTC).plusDays(5);
            String createWindowBody = """
                    {
                      "groundName": "Multi Instance %s",
                      "groundCode": "%s",
                      "date": "%s",
                      "startTime": "07:00",
                      "capacity": 100
                    }
                    """.formatted(code, code, windowDate);

            HttpResponse<String> windowResponse = httpClient.send(
                    HttpRequest.newBuilder(URI.create(baseUrlA + "/api/v1/parking-windows"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(createWindowBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertThat(windowResponse.statusCode()).isEqualTo(201);
            String windowId = objectMapper.readTree(windowResponse.body()).get("id").asText();

            LocalDate todayUtc = LocalDate.now(ZoneOffset.UTC);
            int startYear = todayUtc.getMonthValue() >= 4 ? todayUtc.getYear() : todayUtc.getYear() - 1;
            String expectedFy = String.format("%d-%02d", startYear, (startYear + 1) % 100);

            CountDownLatch readyLatch = new CountDownLatch(totalBookings);
            CountDownLatch startGate = new CountDownLatch(1);
            List<Future<String>> futures = new ArrayList<>(totalBookings);

            for (int i = 0; i < totalBookings; i++) {
                final int index = i;
                final String targetBaseUrl = (i % 2 == 0) ? baseUrlA : baseUrlB;
                String payload = bookingPayload(index, 1, String.format("KL09CD%04d", index));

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
                    assertThat(response.statusCode()).isEqualTo(201);
                    return objectMapper.readTree(response.body()).get("receiptNumber").asText();
                }));
            }

            assertThat(readyLatch.await(10, TimeUnit.SECONDS)).isTrue();
            startGate.countDown();

            List<String> receipts = new ArrayList<>(totalBookings);
            for (Future<String> future : futures) {
                receipts.add(future.get(30, TimeUnit.SECONDS));
            }

            Set<String> expected = IntStream.rangeClosed(1, totalBookings)
                    .mapToObj(n -> String.format("%s/%s/%06d", code, expectedFy, n))
                    .collect(Collectors.toSet());

            assertThat(receipts).containsExactlyInAnyOrderElementsOf(expected);
            JdbcTemplate sharedJdbc = instanceA.getBean(JdbcTemplate.class);
            assertThat(sharedJdbc.queryForObject(
                    "SELECT last_value FROM receipt_sequences WHERE ground_code = ? AND financial_year = ?",
                    Long.class, code, expectedFy)).isEqualTo((long) totalBookings);
        } finally {
            executor.shutdownNow();
            if (instanceB != null) {
                instanceB.close();
            }
            instanceA.close();
        }
    }

    @Test
    void concurrentCrossWindowSameKeyOnSameGround_leavesNoSequenceGap() throws Exception {
        String code = "XK" + randomCodeSuffix(4);
        String windowA = createWindow("CrossGap A " + code, code, LocalDate.of(2027, 4, 20), "06:00", 10);
        String windowB = createWindow("CrossGap B " + code, code, LocalDate.of(2027, 4, 20), "14:00", 10);
        String sharedKey = "p5-cross-gap-" + UUID.randomUUID();
        String payload = bookingPayload(1, 1, "KL01ZZ0001");

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch readyLatch = new CountDownLatch(2);
        CountDownLatch startGate = new CountDownLatch(1);
        try {
            Future<Integer> first = executor.submit(() -> {
                readyLatch.countDown();
                startGate.await();
                return mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowA)
                                .header("Idempotency-Key", sharedKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(payload))
                        .andReturn().getResponse().getStatus();
            });
            Future<Integer> second = executor.submit(() -> {
                readyLatch.countDown();
                startGate.await();
                return mockMvc.perform(post("/api/v1/parking-windows/{windowId}/bookings", windowB)
                                .header("Idempotency-Key", sharedKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(payload))
                        .andReturn().getResponse().getStatus();
            });

            assertThat(readyLatch.await(10, TimeUnit.SECONDS)).isTrue();
            startGate.countDown();

            List<Integer> statuses = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            assertThat(statuses).containsExactlyInAnyOrder(201, 422);
        } finally {
            executor.shutdownNow();
        }

        // Next valid booking on the same ground MUST be 000002 (rolled-back conflict left zero gap).
        String nextReceipt = createBookingAndReturnReceipt(windowA, 2, "KL01ZZ0002", null);
        assertThat(nextReceipt).isEqualTo(code + "/2026-27/000002");
    }

    @Test
    void omittedGroundCode_derivesFallbackAndGeneratesValidReceiptNumber() throws Exception {
        String groundName = "Pamba" + randomCodeSuffix(3);
        MvcResult windowResult = mockMvc.perform(post("/api/v1/parking-windows")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "groundName": "%s",
                                  "date": "2027-04-02",
                                  "startTime": "08:00",
                                  "capacity": 5
                                }
                                """.formatted(groundName)))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode windowJson = objectMapper.readTree(windowResult.getResponse().getContentAsString());
        String derivedCode = windowJson.get("groundCode").asText();
        String windowId = windowJson.get("id").asText();

        assertThat(derivedCode).isEqualTo(groundName.toUpperCase());
        assertThat(createBookingAndReturnReceipt(windowId, 1, "KL01AA0001", null))
                .isEqualTo(derivedCode + "/2026-27/000001");
    }

    @Test
    void invalidGroundCode_returns400ValidationError() throws Exception {
        for (String invalidCode : List.of("N", "   ", "NLK-01", "ABCDEFGHIJK")) {
            mockMvc.perform(post("/api/v1/parking-windows")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "groundName": "Nilakkal Bad Code",
                                      "groundCode": "%s",
                                      "date": "2027-04-02",
                                      "startTime": "08:00",
                                      "capacity": 10
                                    }
                                    """.formatted(invalidCode)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("groundCode"));
        }
    }

    private String createWindow(String groundName, String groundCode, LocalDate date, String startTime, int capacity) throws Exception {
        String payload = """
                {
                  "groundName": "%s",
                  "groundCode": "%s",
                  "date": "%s",
                  "startTime": "%s",
                  "capacity": %d
                }
                """.formatted(groundName, groundCode, date, startTime, capacity);

        MvcResult result = mockMvc.perform(post("/api/v1/parking-windows")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.groundCode").value(groundCode.toUpperCase()))
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString())
                .get("id")
                .asText();
    }

    private String createBookingAndReturnReceipt(String windowId, int index, String vehicle, String idempotencyKey) throws Exception {
        var request = post("/api/v1/parking-windows/{windowId}/bookings", windowId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(bookingPayload(index, 1, vehicle));
        if (idempotencyKey != null) {
            request = request.header("Idempotency-Key", idempotencyKey);
        }

        MvcResult result = mockMvc.perform(request)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.receiptNumber").isNotEmpty())
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return json.get("receiptNumber").asText();
    }

    private String bookingPayload(int index, int spacesBooked, String vehicle) {
        return """
                {
                  "pilgrimName": "Pilgrim %02d",
                  "phoneNumber": "987654%04d",
                  "spacesBooked": %d,
                  "vehicleRegistrationNumbers": ["%s"]
                }
                """.formatted(index, index, spacesBooked, vehicle);
    }

    private String randomCodeSuffix(int length) {
        return UUID.randomUUID().toString().replace("-", "").substring(0, length).toUpperCase();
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
}
