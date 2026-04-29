package com.allwage.clockin.service;

import com.allwage.clockin.model.ClockEventDocument;
import com.allwage.clockin.model.EmployeeDocument;
import com.allwage.clockin.model.SiteDocument;
import com.allwage.clockin.model.TeamDocument;
import com.allwage.clockin.model.ZoneDocument;
import com.allwage.clockin.model.value.EffectiveRules;
import com.allwage.clockin.model.value.OperatingHours;
import com.allwage.clockin.model.value.ValidationDetail;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Validates whether an employee's GPS location is within an active geofence zone
 * at the time of their clock event.
 *
 * Validation steps:
 *   1. Filter zones to those active at the event timestamp (date range + operating hours)
 *   2. Resolve effective rules via RuleResolver (Site → Team → Employee merge)
 *   3. Check distance from employee to each active zone (primary zones first)
 *   4. Return a ValidationResult containing status, matched zone, and full detail snapshot
 *
 * Distance is computed using the haversine formula, which accounts for Earth's curvature.
 * Accurate to ~0.3% for the short distances (metres to kilometres) relevant here.
 */
@Component
public class GeofenceValidator {

    private static final double EARTH_RADIUS_METRES = 6_371_000.0;

    private final RuleResolver ruleResolver;

    public GeofenceValidator(RuleResolver ruleResolver) {
        this.ruleResolver = ruleResolver;
    }

    /**
     * Validates a clock event against the site's geofence zones.
     *
     * @param site       The site containing the zones to validate against.
     * @param team       The employee's team at this site. Null if no team is assigned.
     * @param assignment The employee's site assignment with individual rule overrides.
     * @param lat        Employee's reported GPS latitude.
     * @param lng        Employee's reported GPS longitude.
     * @param eventTime  The device timestamp of the clock event, used for temporal validation.
     * @return A ValidationResult containing the status, effective rules, and full detail snapshot.
     */
    public ValidationResult validate(
            SiteDocument site,
            TeamDocument team,
            EmployeeDocument.SiteAssignment assignment,
            double lat,
            double lng,
            ZonedDateTime eventTime
    ) {
        // Step 1: filter to zones active at the event time
        // Primary zones sorted first so we match them before non-primary zones
        List<ZoneDocument> activeZones = site.zones().stream()
                .filter(zone -> isZoneActive(zone, eventTime))
                .sorted(Comparator.comparing(ZoneDocument::isPrimaryZone).reversed())
                .toList();

        // Step 2: resolve effective rules for this employee at this site
        EffectiveRules rules = ruleResolver.resolve(site, team, assignment, eventTime);

        // Step 3: no active zones — record the event but mark it invalid
        if (activeZones.isEmpty()) {
            return new ValidationResult(
                    ClockEventDocument.ClockStatus.INVALID_NO_ACTIVE_ZONE,
                    rules,
                    new ValidationDetail(null, null, null, null,
                            "No geofence zones were active at the time of this clock-in.")
            );
        }

        // Step 4: check each active zone, primary first
        ZoneDocument nearestZone = activeZones.getFirst();
        double nearestDistance = haversineMetres(lat, lng,
                nearestZone.centre().lat(), nearestZone.centre().lng());

        for (ZoneDocument zone : activeZones) {
            double distance = haversineMetres(lat, lng,
                    zone.centre().lat(), zone.centre().lng());

            // Track the nearest zone for the failure detail message
            if (distance < nearestDistance) {
                nearestDistance = distance;
                nearestZone = zone;
            }

            double effectiveRadius = zone.radiusMetres() + rules.toleranceMetres();

            if (distance <= effectiveRadius) {
                // Employee is within this zone
                ClockEventDocument.ClockStatus status = resolveMatchedStatus(zone, rules);
                return new ValidationResult(
                        status,
                        rules,
                        new ValidationDetail(
                                zone.id(),
                                zone.name(),
                                Math.round(distance * 10.0) / 10.0,
                                effectiveRadius,
                                null
                        )
                );
            }
        }

        // Employee was outside all active zones
        double effectiveRadius = nearestZone.radiusMetres() + rules.toleranceMetres();
        return new ValidationResult(
                ClockEventDocument.ClockStatus.INVALID_LOCATION,
                rules,
                new ValidationDetail(
                        null,
                        null,
                        Math.round(nearestDistance * 10.0) / 10.0,
                        effectiveRadius,
                        String.format(
                                "Employee is %.1fm from the nearest active zone (%s). Effective radius is %.1fm.",
                                nearestDistance, nearestZone.name(), effectiveRadius)
                )
        );
    }

    /**
     * Determines the clock status when the employee is within a matched zone.
     * PENDING_APPROVAL if the zone is non-primary and approvalRequired=true.
     * VALID otherwise.
     */
    private ClockEventDocument.ClockStatus resolveMatchedStatus(
            ZoneDocument zone, EffectiveRules rules) {
        if (!zone.isPrimaryZone() && rules.approvalRequired()) {
            return ClockEventDocument.ClockStatus.PENDING_APPROVAL;
        }
        return ClockEventDocument.ClockStatus.VALID;
    }

    /**
     * Determines whether a zone is active at the given timestamp.
     * All three conditions must hold:
     *   1. Event date is within [effectiveFrom, effectiveTo]
     *   2. Event day-of-week is in operatingHours.days (if set)
     *   3. Event time is within operatingHours time window (if set)
     *
     * @param zone      The zone to check.
     * @param timestamp The event timestamp in SAST.
     * @return true if the zone is active at the given moment.
     */
    boolean isZoneActive(ZoneDocument zone, ZonedDateTime timestamp) {
        LocalDate date = timestamp.toLocalDate();
        LocalTime time = timestamp.toLocalTime();

        // Check effective date range
        if (date.isBefore(zone.effectiveFrom())) return false;
        if (zone.effectiveTo() != null && date.isAfter(zone.effectiveTo())) return false;

        // No operating hours = active 24/7
        if (zone.operatingHours() == null) return true;

        OperatingHours hours = zone.operatingHours();

        // Check day of week
        if (hours.days() != null && !hours.days().contains(timestamp.getDayOfWeek())) {
            return false;
        }

        // Check time window (delegates to RuleResolver which handles midnight-spanning)
        return ruleResolver.isTimeInWindow(time, hours);
    }

    /**
     * Computes the great-circle distance in metres between two GPS coordinates
     * using the haversine formula.
     *
     * Accurate to ~0.3% for distances up to a few kilometres — sufficient for
     * geofence validation where zones are typically 50–200m in radius.
     *
     * @param lat1 Latitude of point 1 in decimal degrees.
     * @param lng1 Longitude of point 1 in decimal degrees.
     * @param lat2 Latitude of point 2 in decimal degrees.
     * @param lng2 Longitude of point 2 in decimal degrees.
     * @return Distance in metres.
     */
    double haversineMetres(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);

        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);

        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));

        return EARTH_RADIUS_METRES * c;
    }

    /**
     * The result of a geofence validation check.
     * Contains the resolved status, the effective rules that were applied,
     * and the full validation detail for snapshotting into the clock event document.
     */
    public record ValidationResult(
            ClockEventDocument.ClockStatus status,
            EffectiveRules effectiveRules,
            ValidationDetail validationDetail
    ) {}
}
