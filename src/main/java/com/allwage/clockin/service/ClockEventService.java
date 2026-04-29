package com.allwage.clockin.service;

import com.allwage.clockin.model.ClockEventDocument;
import com.allwage.clockin.model.ClockEventDocument.ClockStatus;
import com.allwage.clockin.model.ClockEventDocument.ClockType;
import com.allwage.clockin.model.ClockEventDocument.LocationSnapshot;
import com.allwage.clockin.model.EmployeeDocument;
import com.allwage.clockin.model.SiteDocument;
import com.allwage.clockin.model.TeamDocument;
import com.allwage.clockin.store.DocumentStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Orchestrates the full clock-in/out pipeline:
 *
 *   1. Idempotency check — return existing result if eventId already processed
 *   2. Load site and employee — 404 if not found
 *   3. Geofence validation — temporal zone filtering + distance + rule resolution
 *   4. Persist immutable clock event document with snapshotted rules and validation detail
 *   5. Send WhatsApp confirmation (async, non-blocking — failure does not fail the clock-in)
 *   6. Publish to SSE stream for real-time dashboard
 *
 * This service is intentionally free of HTTP concerns — it works with domain
 * objects only. The controller handles request/response mapping.
 */
@Service
public class ClockEventService {

    private static final Logger log = LoggerFactory.getLogger(ClockEventService.class);

    private final DocumentStore store;
    private final GeofenceValidator geofenceValidator;
    private final WhatsAppClient whatsAppClient;
    private final SsePublisher ssePublisher;

    public ClockEventService(
            DocumentStore store,
            GeofenceValidator geofenceValidator,
            WhatsAppClient whatsAppClient,
            SsePublisher ssePublisher
    ) {
        this.store             = store;
        this.geofenceValidator = geofenceValidator;
        this.whatsAppClient    = whatsAppClient;
        this.ssePublisher      = ssePublisher;
    }

    /**
     * Process a clock-in or clock-out request from the mobile app.
     *
     * @param eventId        Client-generated idempotency key. If already seen, returns original result.
     * @param employeeId     The employee performing the clock event.
     * @param siteId         The site the employee is clocking in at.
     * @param type           CLOCK_IN or CLOCK_OUT.
     * @param lat            Employee's reported GPS latitude.
     * @param lng            Employee's reported GPS longitude.
     * @param accuracyMetres Device's self-reported GPS accuracy.
     * @param eventTimestamp Device timestamp of the clock event — used for temporal validation.
     * @return The resulting ClockEventDocument, whether new or previously processed.
     * @throws SiteNotFoundException     if the siteId does not exist.
     * @throws EmployeeNotFoundException if the employeeId does not exist.
     */
    public ClockEventDocument process(
            String eventId,
            String employeeId,
            String siteId,
            ClockType type,
            double lat,
            double lng,
            double accuracyMetres,
            ZonedDateTime eventTimestamp
    ) {
        // Step 1: idempotency check — return immediately if already processed
        Optional<ClockEventDocument> existing = store.findByEventId(eventId);
        if (existing.isPresent()) {
            log.info("Duplicate eventId {} — returning original result", eventId);
            return existing.get();
        }

        // Step 2: load site and employee — fail fast if not found
        SiteDocument site = store.findById("sites", siteId, SiteDocument.class)
                .orElseThrow(() -> new SiteNotFoundException(siteId));

        EmployeeDocument employee = store.findById("employees", employeeId, EmployeeDocument.class)
                .orElseThrow(() -> new EmployeeNotFoundException(employeeId));

        // Find this employee's assignment for the given site
        EmployeeDocument.SiteAssignment assignment = employee.siteAssignments().stream()
                .filter(a -> a.siteId().equals(siteId))
                .findFirst()
                .orElseThrow(() -> new EmployeeNotFoundException(
                        "Employee " + employeeId + " is not assigned to site " + siteId));

        // Load team if the employee has one at this site
        TeamDocument team = null;
        if (assignment.teamId() != null) {
            team = store.findById("teams", assignment.teamId(), TeamDocument.class)
                    .orElse(null); // missing team is non-fatal — falls back to site rules
        }

        // Step 3: geofence validation
        ZonedDateTime serverReceivedAt = ZonedDateTime.now();
        GeofenceValidator.ValidationResult validation = geofenceValidator.validate(
                site, team, assignment, lat, lng, eventTimestamp);

        // Step 4: build and persist immutable clock event document
        boolean notificationSent = false;
        ClockEventDocument event = new ClockEventDocument(
                UUID.randomUUID().toString(),
                eventId,
                employeeId,
                siteId,
                type,
                validation.status(),
                new LocationSnapshot(lat, lng, accuracyMetres),
                eventTimestamp,
                serverReceivedAt,
                validation.validationDetail(),
                validation.effectiveRules(),
                notificationSent,
                serverReceivedAt
        );

        store.saveClockEvent(event);
        log.info("Clock event {} persisted — status: {}", eventId, event.status());

        // Step 5: send WhatsApp notification — async, non-blocking
        // Failure to notify does not fail the clock-in
        sendNotificationAsync(employee, event);

        // Step 6: publish to SSE stream for real-time dashboard
        ssePublisher.publish(event);

        return event;
    }

    /**
     * Retrieves a clock event by its internal server-generated ID.
     *
     * @param id The internal clock event ID (not the client eventId)
     * @return The clock event if found
     */
    public Optional<ClockEventDocument> findById(String id) {
        return store.findById("clocks", id, ClockEventDocument.class);
    }

    /**
     * Retrieves all clock events for a specific site, optionally filtered by status.
     *
     * @param siteId The site to query
     * @param status Optional status filter — null returns all statuses
     * @return Matching clock events ordered by eventTimestamp descending
     */
    public List<ClockEventDocument> findBySite(String siteId, ClockStatus status) {
        return store.findAll("clocks", ClockEventDocument.class).stream()
                .filter(e -> e.siteId().equals(siteId))
                .filter(e -> status == null || e.status() == status)
                .sorted((a, b) -> b.eventTimestamp().compareTo(a.eventTimestamp()))
                .toList();
    }

    /**
     * Sends a WhatsApp confirmation to the employee.
     * Runs in the calling thread but is fire-and-forget — exceptions are caught
     * and logged, never propagated. The clock event is already persisted at this point.
     *
     * In production this would be dispatched to a message queue or async executor
     * to truly decouple notification delivery from the request thread.
     */
    private void sendNotificationAsync(EmployeeDocument employee, ClockEventDocument event) {
        try {
            String message = buildNotificationMessage(event);
            boolean sent = whatsAppClient.sendMessage(employee.whatsappNumber(), message);
            if (!sent) {
                log.warn("WhatsApp notification failed for event {} — employee {}",
                        event.eventId(), employee.id());
            }
        } catch (Exception e) {
            log.error("Unexpected error sending WhatsApp notification for event {}",
                    event.eventId(), e);
        }
    }

    /**
     * Builds a human-readable WhatsApp message based on the clock event outcome.
     *
     * @param event The persisted clock event
     * @return A message string suitable for sending to the employee via WhatsApp
     */
    private String buildNotificationMessage(ClockEventDocument event) {
        return switch (event.status()) {
            case VALID -> String.format(
                    "✅ Clock-%s confirmed. You are within %s.",
                    event.type() == ClockType.CLOCK_IN ? "in" : "out",
                    event.validationDetail().matchedZoneName());
            case INVALID_LOCATION -> String.format(
                    "❌ Clock-%s rejected. You are %.1fm outside the nearest active zone. " +
                    "Please ensure you are at the job site.",
                    event.type() == ClockType.CLOCK_IN ? "in" : "out",
                    event.validationDetail().distanceToZoneCentreMetres());
            case INVALID_NO_ACTIVE_ZONE ->
                    "❌ Clock-in rejected. No active zones at this time. " +
                    "Please check operating hours with your site manager.";
            case PENDING_APPROVAL ->
                    "⏳ Clock-in received and awaiting manager approval. " +
                    "You will be notified once reviewed.";
            case DUPLICATE ->
                    "ℹ️ This clock-in was already recorded.";
        };
    }

    // -------------------------------------------------------------------------
    // Domain exceptions
    // -------------------------------------------------------------------------

    public static class SiteNotFoundException extends RuntimeException {
        public SiteNotFoundException(String siteId) {
            super("Site not found: " + siteId);
        }
    }

    public static class EmployeeNotFoundException extends RuntimeException {
        public EmployeeNotFoundException(String message) {
            super(message);
        }
    }
}
