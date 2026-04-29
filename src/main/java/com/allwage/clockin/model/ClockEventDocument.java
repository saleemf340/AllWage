package com.allwage.clockin.model;

import com.allwage.clockin.model.value.EffectiveRules;
import com.allwage.clockin.model.value.ValidationDetail;

import java.time.ZonedDateTime;

/**
 * Immutable record of a clock-in or clock-out attempt.
 *
 * Never modified after creation. Manager approvals create a separate
 * linked document — the original always reflects what the system decided automatically.
 * effectiveRules and validationDetail are snapshotted at event time, so future
 * config changes cannot alter historical records.
 */
public record ClockEventDocument(
        String id,
        /** Client-generated idempotency key. If already seen, return the original result without reprocessing. */
        String eventId,
        String employeeId,
        String siteId,
        ClockType type,
        ClockStatus status,
        LocationSnapshot location,
        /** Device timestamp — used for validation. Trusted but recorded alongside serverReceivedAt for anomaly detection. */
        ZonedDateTime eventTimestamp,
        ZonedDateTime serverReceivedAt,
        ValidationDetail validationDetail,
        EffectiveRules effectiveRules,
        boolean notificationSent,
        ZonedDateTime createdAt
) {

    public enum ClockType { CLOCK_IN, CLOCK_OUT }

    public enum ClockStatus {
        VALID,
        INVALID_LOCATION,
        /** No zone was active at the event time. Event still recorded for audit. */
        INVALID_NO_ACTIVE_ZONE,
        /** Within a non-primary zone when approvalRequired=true. Awaits manager review. */
        PENDING_APPROVAL,
        /** eventId already processed. Original result returned, no new record created. */
        DUPLICATE
    }

    public record LocationSnapshot(double lat, double lng, double accuracyMetres) {}
}
