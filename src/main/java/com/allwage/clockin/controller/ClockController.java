package com.allwage.clockin.controller;

import com.allwage.clockin.model.ClockEventDocument;
import com.allwage.clockin.model.ClockEventDocument.ClockStatus;
import com.allwage.clockin.service.ClockEventService;
import com.allwage.clockin.service.SsePublisher;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.UUID;

/**
 * REST controller for clock-in/out operations and real-time dashboard streaming.
 *
 * All endpoints return the ApiResponse envelope:
 *   success: { "data": { ... }, "error": null }
 *   error:   { "data": null, "error": { "code": "...", "message": "..." } }
 *
 * POST /api/clocks       — process a clock event from the mobile app
 * GET  /api/clocks       — query clock events for a site (audit trail)
 * GET  /api/clocks/{id}  — get a single clock event by internal ID
 * GET  /api/clocks/stream — SSE stream for real-time dashboard
 */
@RestController
@RequestMapping("/api/clocks")
public class ClockController {

    private final ClockEventService clockEventService;
    private final SsePublisher ssePublisher;

    public ClockController(ClockEventService clockEventService, SsePublisher ssePublisher) {
        this.clockEventService = clockEventService;
        this.ssePublisher      = ssePublisher;
    }

    /**
     * Process a clock-in or clock-out event from the mobile app.
     *
     * Returns 200 for all processed events including INVALID_LOCATION and
     * PENDING_APPROVAL — the request was valid and processed. A 4xx would
     * cause the mobile app to retry, resulting in duplicate events.
     *
     * Returns 400 for malformed requests (validation failures).
     * Returns 404 if the siteId or employeeId does not exist.
     */
    @PostMapping
    public ResponseEntity<ApiResponse<ClockEventResponse>> clock(
            @Valid @RequestBody ClockRequest request) {

        ClockEventDocument event = clockEventService.process(
                request.eventId(),
                request.employeeId(),
                request.siteId(),
                request.type(),
                request.latitude(),
                request.longitude(),
                request.accuracyMetres(),
                request.eventTimestamp()
        );

        return ResponseEntity.ok(ApiResponse.success(ClockEventResponse.from(event)));
    }

    /**
     * Query clock events for a site within an optional time range and status filter.
     * Used by the audit trail and dashboard for historical data.
     *
     * @param siteId Required — filter to a specific site.
     * @param status Optional — filter by clock status (VALID, INVALID_LOCATION, etc.)
     */
    @GetMapping
    public ResponseEntity<ApiResponse<ClockListResponse>> getAll(
            @RequestParam String siteId,
            @RequestParam(required = false) ClockStatus status) {

        List<ClockEventDocument> events = clockEventService.findBySite(siteId, status);
        return ResponseEntity.ok(ApiResponse.success(
                new ClockListResponse(events, events.size())));
    }

    /**
     * Get a single clock event by its internal server-generated ID.
     */
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<ClockEventDocument>> getById(@PathVariable String id) {
        return clockEventService.findById(id)
                .map(event -> ResponseEntity.ok(ApiResponse.<ClockEventDocument>success(event)))
                .orElse(ResponseEntity.notFound().<ApiResponse<ClockEventDocument>>build());
    }

    /**
     * SSE endpoint for real-time dashboard.
     * Clients connect and receive clock events as they are processed.
     * Optional siteId param filters the stream to a single site (filtering
     * is handled client-side in this implementation — a future enhancement
     * would push site-scoped emitters to avoid broadcasting unnecessary events).
     *
     * Reconnection is handled automatically by the browser's EventSource API.
     */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        return ssePublisher.subscribe(UUID.randomUUID().toString());
    }

    // -------------------------------------------------------------------------
    // Response DTOs
    // -------------------------------------------------------------------------

    /**
     * Slim response for POST /api/clocks — contains only what the mobile app needs.
     * The full ClockEventDocument is available via GET /api/clocks/{id} if needed.
     */
    public record ClockEventResponse(
            String clockEventId,
            String eventId,
            ClockStatus status,
            String message,
            String validatedAt
    ) {
        static ClockEventResponse from(ClockEventDocument event) {
            return new ClockEventResponse(
                    event.id(),
                    event.eventId(),
                    event.status(),
                    buildMessage(event),
                    event.serverReceivedAt().toString()
            );
        }

        private static String buildMessage(ClockEventDocument event) {
            return switch (event.status()) {
                case VALID -> "Clock-in accepted. You are within " +
                        event.validationDetail().matchedZoneName() + ".";
                case INVALID_LOCATION -> "Clock-in rejected. You are outside the job site.";
                case INVALID_NO_ACTIVE_ZONE -> "Clock-in rejected. No active zones at this time.";
                case PENDING_APPROVAL -> "Clock-in received. Awaiting manager approval.";
                case DUPLICATE -> "Already processed.";
            };
        }
    }

    public record ClockListResponse(List<ClockEventDocument> events, int total) {}
}
