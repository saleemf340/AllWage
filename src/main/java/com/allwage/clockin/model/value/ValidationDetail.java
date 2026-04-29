package com.allwage.clockin.model.value;

/**
 * The geofence check result for a clock event. Snapshotted into ClockEventDocument
 * so managers can see exactly why a clock-in was accepted or rejected,
 * even after zone configuration changes.
 */
public record ValidationDetail(
        /** Zone the employee matched, null if none. */
        String matchedZoneId,
        /** Stored here so the audit record is self-contained even if the zone is renamed later. */
        String matchedZoneName,
        /** Distance to nearest active zone centre. Useful for GPS anomaly review. */
        Double distanceToZoneCentreMetres,
        /** zone.radiusMetres + effectiveRules.toleranceMetres */
        Double effectiveRadiusWithToleranceMetres,
        /** Human-readable reason for rejection. null for VALID and PENDING_APPROVAL. */
        String failureReason
) {}
