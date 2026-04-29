package com.allwage.clockin.controller;

import com.allwage.clockin.model.ClockEventDocument.ClockStatus;
import com.allwage.clockin.store.DocumentStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Integration tests for POST /api/clocks.
 *
 * Uses the seeded demo data (site-001, emp-001, emp-002) loaded by DataSeeder.
 * Tests verify the full pipeline end to end — from HTTP request through
 * validation to persisted event and response envelope.
 *
 * Clocks collection is cleared before each test to ensure isolation.
 * Site/employee/team data is left intact (seeded once on startup).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ClockControllerTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private DocumentStore store;

    @BeforeEach
    void setUp() {
        store.clearCollection("clocks");
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private HttpHeaders jsonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    /**
     * Builds a clock request body. eventTimestamp is set to a weekday 08:00 SAST
     * so the Main Entrance zone (weekdays 06:00-18:00) is active by default.
     *
     * @param eventId  client-generated idempotency key
     * @param lat      employee latitude
     * @param lng      employee longitude
     */
    private String clockRequest(String eventId, double lat, double lng) {
        return """
            {
                "eventId": "%s",
                "employeeId": "emp-002",
                "siteId": "site-001",
                "type": "CLOCK_IN",
                "latitude": %s,
                "longitude": %s,
                "accuracyMetres": 15.0,
                "eventTimestamp": "2025-04-28T08:00:00+02:00"
            }
            """.formatted(eventId, lat, lng);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> postClock(String body) {
        return restTemplate.postForObject(
                "/api/clocks",
                new HttpEntity<>(body, jsonHeaders()),
                Map.class
        );
    }

    // -------------------------------------------------------------------------
    // Happy path
    // -------------------------------------------------------------------------

    @Nested
    @DisplayName("Valid clock-in")
    class ValidClockIn {

        @Test
        @DisplayName("Returns 200 with VALID status when employee is inside zone")
        void validClockInReturns200() {
            // -26.2044, 28.0476 is ~45m from zone-001 centre — inside 100m radius + 30m tolerance
            ResponseEntity<Map> response = restTemplate.postForEntity(
                    "/api/clocks",
                    new HttpEntity<>(clockRequest(UUID.randomUUID().toString(), -26.2044, 28.0476),
                            jsonHeaders()),
                    Map.class
            );

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);

            Map<?, ?> data = (Map<?, ?>) response.getBody().get("data");
            assertThat(data.get("status")).isEqualTo("VALID");
            assertThat(data.get("clockEventId")).isNotNull();
            assertThat(data.get("message")).asString().contains("Main Entrance");
        }

        @Test
        @DisplayName("Persists the clock event to the store")
        void validClockInIsPersisted() {
            postClock(clockRequest(UUID.randomUUID().toString(), -26.2044, 28.0476));

            assertThat(store.findAll("clocks", Object.class)).hasSize(1);
        }
    }

    // -------------------------------------------------------------------------
    // Invalid location
    // -------------------------------------------------------------------------

    @Nested
    @DisplayName("Invalid location")
    class InvalidLocation {

        @Test
        @DisplayName("Returns 200 with INVALID_LOCATION when employee is outside all zones")
        void invalidLocationReturns200NotError() {
            // -26.2200, 28.0700 is ~400m from zone centre — outside all zones
            Map<?, ?> response = postClock(
                    clockRequest(UUID.randomUUID().toString(), -26.2200, 28.0700));

            Map<?, ?> data = (Map<?, ?>) response.get("data");
            assertThat(data.get("status")).isEqualTo("INVALID_LOCATION");
            // Confirm 200 — not a 4xx — so mobile app does not retry
            assertThat(response.get("error")).isNull();
        }

        @Test
        @DisplayName("INVALID_LOCATION event is still persisted to the store")
        void invalidLocationEventIsPersisted() {
            postClock(clockRequest(UUID.randomUUID().toString(), -26.2200, 28.0700));

            assertThat(store.findAll("clocks", Object.class)).hasSize(1);
        }
    }

    // -------------------------------------------------------------------------
    // Idempotency
    // -------------------------------------------------------------------------

    @Nested
    @DisplayName("Idempotency")
    class Idempotency {

        @Test
        @DisplayName("Same eventId submitted twice creates only one record")
        void duplicateEventIdCreatesOneRecord() {
            String eventId = UUID.randomUUID().toString();
            String body = clockRequest(eventId, -26.2044, 28.0476);

            postClock(body);
            postClock(body); // duplicate

            assertThat(store.findAll("clocks", Object.class)).hasSize(1);
        }

        @Test
        @DisplayName("Duplicate request returns the original result")
        void duplicateRequestReturnsOriginalResult() {
            String eventId = UUID.randomUUID().toString();
            String body = clockRequest(eventId, -26.2044, 28.0476);

            Map<?, ?> first  = postClock(body);
            Map<?, ?> second = postClock(body);

            Map<?, ?> firstData  = (Map<?, ?>) first.get("data");
            Map<?, ?> secondData = (Map<?, ?>) second.get("data");

            // Both responses should reference the same clock event ID
            assertThat(firstData.get("clockEventId"))
                    .isEqualTo(secondData.get("clockEventId"));
        }

        @Test
        @DisplayName("Different eventIds for same employee creates two records")
        void differentEventIdsCreateTwoRecords() {
            postClock(clockRequest(UUID.randomUUID().toString(), -26.2044, 28.0476));
            postClock(clockRequest(UUID.randomUUID().toString(), -26.2044, 28.0476));

            assertThat(store.findAll("clocks", Object.class)).hasSize(2);
        }
    }

    // -------------------------------------------------------------------------
    // Validation errors
    // -------------------------------------------------------------------------

    @Nested
    @DisplayName("Request validation")
    class RequestValidation {

        @Test
        @DisplayName("Returns 400 when eventId is missing")
        void missingEventIdReturns400() {
            String body = """
                {
                    "employeeId": "emp-002",
                    "siteId": "site-001",
                    "type": "CLOCK_IN",
                    "latitude": -26.2044,
                    "longitude": 28.0476,
                    "accuracyMetres": 15.0,
                    "eventTimestamp": "2025-04-28T08:00:00+02:00"
                }
                """;

            ResponseEntity<Map> response = restTemplate.postForEntity(
                    "/api/clocks",
                    new HttpEntity<>(body, jsonHeaders()),
                    Map.class
            );

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            Map<?, ?> error = (Map<?, ?>) response.getBody().get("error");
            assertThat(error.get("code")).isEqualTo("VALIDATION_ERROR");
        }

        @Test
        @DisplayName("Returns 404 when siteId does not exist")
        void unknownSiteReturns404() {
            String body = """
                {
                    "eventId": "%s",
                    "employeeId": "emp-002",
                    "siteId": "site-does-not-exist",
                    "type": "CLOCK_IN",
                    "latitude": -26.2044,
                    "longitude": 28.0476,
                    "accuracyMetres": 15.0,
                    "eventTimestamp": "2025-04-28T08:00:00+02:00"
                }
                """.formatted(UUID.randomUUID().toString());

            ResponseEntity<Map> response = restTemplate.postForEntity(
                    "/api/clocks",
                    new HttpEntity<>(body, jsonHeaders()),
                    Map.class
            );

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            Map<?, ?> error = (Map<?, ?>) response.getBody().get("error");
            assertThat(error.get("code")).isEqualTo("SITE_NOT_FOUND");
        }

        @Test
        @DisplayName("Returns 404 when employeeId does not exist")
        void unknownEmployeeReturns404() {
            String body = """
                {
                    "eventId": "%s",
                    "employeeId": "emp-does-not-exist",
                    "siteId": "site-001",
                    "type": "CLOCK_IN",
                    "latitude": -26.2044,
                    "longitude": 28.0476,
                    "accuracyMetres": 15.0,
                    "eventTimestamp": "2025-04-28T08:00:00+02:00"
                }
                """.formatted(UUID.randomUUID().toString());

            ResponseEntity<Map> response = restTemplate.postForEntity(
                    "/api/clocks",
                    new HttpEntity<>(body, jsonHeaders()),
                    Map.class
            );

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            Map<?, ?> error = (Map<?, ?>) response.getBody().get("error");
            assertThat(error.get("code")).isEqualTo("EMPLOYEE_NOT_FOUND");
        }
    }
}
