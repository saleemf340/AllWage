package com.allwage.clockin.model;

import com.allwage.clockin.model.value.GeoPoint;
import com.allwage.clockin.model.value.OperatingHours;

import java.time.LocalDate;

/**
 * A circular geofence zone embedded inside a SiteDocument.
 * Zones are never stored separately — always queried with their site.
 *
 * A zone is active only when: date is within [effectiveFrom, effectiveTo],
 * and the current time matches operatingHours. The GeofenceValidator
 * checks all conditions before including a zone in validation.
 */
public record ZoneDocument(
        String id,
        String name,
        GeoPoint centre,
        int radiusMetres,
        /** Primary zones bypass the approvalRequired rule. Non-primary zones trigger PENDING_APPROVAL when approvalRequired=true. */
        boolean isPrimaryZone,
        LocalDate effectiveFrom,
        /** null means permanently active after effectiveFrom. Set (don't delete) when a site moves. */
        LocalDate effectiveTo,
        /** null means active 24/7. Supports midnight-spanning windows. */
        OperatingHours operatingHours
) {}
