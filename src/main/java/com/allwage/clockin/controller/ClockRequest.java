package com.allwage.clockin.controller;

import com.allwage.clockin.model.ClockEventDocument.ClockType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.ZonedDateTime;

/**
 * Request body for POST /api/clocks.
 * Extends the starter kit version with eventId (idempotency key) and siteId.
 *
 * eventTimestamp is the device time of the clock event — used for geofence
 * temporal validation, not the server receipt time.
 */
public record ClockRequest(

        /** Client-generated idempotency key. Same value on every retry of the same event. */
        @NotBlank(message = "eventId is required")
        String eventId,

        @NotBlank(message = "employeeId is required")
        String employeeId,

        @NotBlank(message = "siteId is required")
        String siteId,

        @NotNull(message = "type is required")
        ClockType type,

        @NotNull(message = "latitude is required")
        Double latitude,

        @NotNull(message = "longitude is required")
        Double longitude,

        @NotNull(message = "accuracyMetres is required")
        Double accuracyMetres,

        /** Device timestamp — ISO 8601 with timezone offset e.g. 2025-04-28T07:32:00+02:00 */
        @NotNull(message = "eventTimestamp is required")
        ZonedDateTime eventTimestamp
) {}
