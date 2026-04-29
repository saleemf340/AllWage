package com.allwage.clockin.service;

import com.allwage.clockin.model.ClockEventDocument;
import com.allwage.clockin.model.EmployeeDocument;
import com.allwage.clockin.model.SiteDocument;
import com.allwage.clockin.model.TeamDocument;
import com.allwage.clockin.model.ZoneDocument;
import com.allwage.clockin.model.value.GeoPoint;
import com.allwage.clockin.model.value.OperatingHours;
import com.allwage.clockin.model.value.RuleOverrides;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class GeofenceValidatorTest {

    private GeofenceValidator validator;

    // Johannesburg CBD — used as zone centre for all tests
    private static final double ZONE_LAT = -26.2041;
    private static final double ZONE_LNG = 28.0473;

    // ~45m away from zone centre — inside a 100m zone
    private static final double INSIDE_LAT  = -26.2044;
    private static final double INSIDE_LNG  = 28.0476;

    // ~400m away from zone centre — outside a 100m zone even with tolerance
    private static final double OUTSIDE_LAT = -26.2080;
    private static final double OUTSIDE_LNG = 28.0520;

    // Monday 08:00 SAST — within weekday business hours
    private static final ZonedDateTime MONDAY_8AM =
            ZonedDateTime.parse("2025-04-28T08:00:00+02:00");

    // Saturday 08:00 SAST — outside weekday-only operating hours
    private static final ZonedDateTime SATURDAY_8AM =
            ZonedDateTime.parse("2025-04-26T08:00:00+02:00");

    @BeforeEach
    void setUp() {
        validator = new GeofenceValidator(new RuleResolver());
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private ZoneDocument weekdayZone(String id, boolean isPrimary, int radiusMetres) {
        return new ZoneDocument(
                id, "Zone " + id,
                new GeoPoint(ZONE_LAT, ZONE_LNG),
                radiusMetres,
                isPrimary,
                LocalDate.of(2025, 1, 1),
                null,
                new OperatingHours(
                        Set.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY,
                               DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY),
                        LocalTime.of(6, 0),
                        LocalTime.of(18, 0)
                )
        );
    }

    private ZoneDocument alwaysActiveZone(String id, boolean isPrimary, int radiusMetres) {
        return new ZoneDocument(id, "Zone " + id,
                new GeoPoint(ZONE_LAT, ZONE_LNG),
                radiusMetres, isPrimary,
                LocalDate.of(2025, 1, 1), null, null);
    }

    private SiteDocument siteWith(ZoneDocument... zones) {
        return new SiteDocument("site-1", "Test Site",
                new RuleOverrides(20, null, 10, false),
                List.of(zones), null, null);
    }

    private EmployeeDocument.SiteAssignment defaultAssignment() {
        return new EmployeeDocument.SiteAssignment("site-1", null,
                new RuleOverrides(null, null, null, null));
    }

    // -------------------------------------------------------------------------
    // Core validation outcomes
    // -------------------------------------------------------------------------

    @Nested
    @DisplayName("Core validation outcomes")
    class CoreOutcomes {

        @Test
        @DisplayName("VALID when employee is within active zone radius plus tolerance")
        void validWhenInsideZone() {
            SiteDocument site = siteWith(weekdayZone("z1", true, 100));

            GeofenceValidator.ValidationResult result = validator.validate(
                    site, null, defaultAssignment(), INSIDE_LAT, INSIDE_LNG, MONDAY_8AM);

            assertThat(result.status()).isEqualTo(ClockEventDocument.ClockStatus.VALID);
            assertThat(result.validationDetail().matchedZoneId()).isEqualTo("z1");
        }

        @Test
        @DisplayName("INVALID_LOCATION when employee is outside all active zones")
        void invalidWhenOutsideAllZones() {
            SiteDocument site = siteWith(weekdayZone("z1", true, 100));

            GeofenceValidator.ValidationResult result = validator.validate(
                    site, null, defaultAssignment(), OUTSIDE_LAT, OUTSIDE_LNG, MONDAY_8AM);

            assertThat(result.status()).isEqualTo(ClockEventDocument.ClockStatus.INVALID_LOCATION);
            assertThat(result.validationDetail().matchedZoneId()).isNull();
            assertThat(result.validationDetail().failureReason()).isNotBlank();
        }

        @Test
        @DisplayName("INVALID_NO_ACTIVE_ZONE when no zones are active at event time")
        void invalidNoActiveZoneOnWeekend() {
            // Zone only active weekdays — Saturday clock-in should find no active zones
            SiteDocument site = siteWith(weekdayZone("z1", true, 100));

            GeofenceValidator.ValidationResult result = validator.validate(
                    site, null, defaultAssignment(), INSIDE_LAT, INSIDE_LNG, SATURDAY_8AM);

            assertThat(result.status())
                    .isEqualTo(ClockEventDocument.ClockStatus.INVALID_NO_ACTIVE_ZONE);
        }

        @Test
        @DisplayName("PENDING_APPROVAL when inside non-primary zone and approvalRequired=true")
        void pendingApprovalForNonPrimaryZone() {
            ZoneDocument nonPrimary = alwaysActiveZone("z1", false, 200);
            SiteDocument site = new SiteDocument("site-1", "Test Site",
                    new RuleOverrides(20, null, 10, true), // approvalRequired=true
                    List.of(nonPrimary), null, null);

            GeofenceValidator.ValidationResult result = validator.validate(
                    site, null, defaultAssignment(), INSIDE_LAT, INSIDE_LNG, MONDAY_8AM);

            assertThat(result.status()).isEqualTo(ClockEventDocument.ClockStatus.PENDING_APPROVAL);
        }

        @Test
        @DisplayName("VALID when inside primary zone even if approvalRequired=true")
        void validForPrimaryZoneEvenWhenApprovalRequired() {
            ZoneDocument primary = alwaysActiveZone("z1", true, 200);
            SiteDocument site = new SiteDocument("site-1", "Test Site",
                    new RuleOverrides(20, null, 10, true), // approvalRequired=true
                    List.of(primary), null, null);

            GeofenceValidator.ValidationResult result = validator.validate(
                    site, null, defaultAssignment(), INSIDE_LAT, INSIDE_LNG, MONDAY_8AM);

            assertThat(result.status()).isEqualTo(ClockEventDocument.ClockStatus.VALID);
        }
    }

    // -------------------------------------------------------------------------
    // Tolerance
    // -------------------------------------------------------------------------

    @Nested
    @DisplayName("Tolerance boundary")
    class Tolerance {

        @Test
        @DisplayName("Employee just outside raw radius but within tolerance is VALID")
        void withinToleranceIsValid() {
            // INSIDE_LAT/LNG is ~45m from zone centre
            // Zone radius=30m, tolerance=20m → effectiveRadius=50m → should be VALID
            ZoneDocument zone = alwaysActiveZone("z1", true, 30);
            SiteDocument site = new SiteDocument("site-1", "Test Site",
                    new RuleOverrides(20, null, 10, false),
                    List.of(zone), null, null);

            GeofenceValidator.ValidationResult result = validator.validate(
                    site, null, defaultAssignment(), INSIDE_LAT, INSIDE_LNG, MONDAY_8AM);

            assertThat(result.status()).isEqualTo(ClockEventDocument.ClockStatus.VALID);
        }

        @Test
        @DisplayName("Employee outside radius and outside tolerance is INVALID_LOCATION")
        void outsideToleranceIsInvalid() {
            // OUTSIDE_LAT/LNG is ~400m from zone centre
            // Zone radius=100m, tolerance=20m → effectiveRadius=120m → INVALID
            ZoneDocument zone = alwaysActiveZone("z1", true, 100);
            SiteDocument site = siteWith(zone);

            GeofenceValidator.ValidationResult result = validator.validate(
                    site, null, defaultAssignment(), OUTSIDE_LAT, OUTSIDE_LNG, MONDAY_8AM);

            assertThat(result.status()).isEqualTo(ClockEventDocument.ClockStatus.INVALID_LOCATION);
        }
    }

    // -------------------------------------------------------------------------
    // Multi-zone sites
    // -------------------------------------------------------------------------

    @Nested
    @DisplayName("Multi-zone sites")
    class MultiZone {

        @Test
        @DisplayName("Primary zone checked before non-primary — matched in primary")
        void primaryZoneCheckedFirst() {
            // Both zones cover INSIDE_LAT/LNG — should match the primary one
            ZoneDocument primary    = alwaysActiveZone("primary", true, 200);
            ZoneDocument nonPrimary = alwaysActiveZone("nonprimary", false, 200);
            SiteDocument site = siteWith(nonPrimary, primary); // non-primary added first

            GeofenceValidator.ValidationResult result = validator.validate(
                    site, null, defaultAssignment(), INSIDE_LAT, INSIDE_LNG, MONDAY_8AM);

            assertThat(result.status()).isEqualTo(ClockEventDocument.ClockStatus.VALID);
            assertThat(result.validationDetail().matchedZoneId()).isEqualTo("primary");
        }

        @Test
        @DisplayName("Falls through to non-primary zone when not in primary")
        void fallsThroughToNonPrimaryZone() {
            // Primary zone is tiny (5m radius) — employee won't be in it
            // Non-primary zone is large — employee will be in it
            ZoneDocument primary    = alwaysActiveZone("primary", true, 5);
            ZoneDocument nonPrimary = alwaysActiveZone("nonprimary", false, 200);
            SiteDocument site = new SiteDocument("site-1", "Test Site",
                    new RuleOverrides(0, null, 10, false), // zero tolerance
                    List.of(primary, nonPrimary), null, null);

            GeofenceValidator.ValidationResult result = validator.validate(
                    site, null, defaultAssignment(), INSIDE_LAT, INSIDE_LNG, MONDAY_8AM);

            assertThat(result.validationDetail().matchedZoneId()).isEqualTo("nonprimary");
        }
    }

    // -------------------------------------------------------------------------
    // Temporal activation
    // -------------------------------------------------------------------------

    @Nested
    @DisplayName("Temporal zone activation")
    class TemporalActivation {

        @Test
        @DisplayName("Zone before effectiveFrom is inactive")
        void zoneBeforeEffectiveFromIsInactive() {
            ZoneDocument futureZone = new ZoneDocument("z1", "Future Zone",
                    new GeoPoint(ZONE_LAT, ZONE_LNG), 200, true,
                    LocalDate.of(2026, 1, 1), // starts next year
                    null, null);
            SiteDocument site = siteWith(futureZone);

            GeofenceValidator.ValidationResult result = validator.validate(
                    site, null, defaultAssignment(), INSIDE_LAT, INSIDE_LNG, MONDAY_8AM);

            assertThat(result.status())
                    .isEqualTo(ClockEventDocument.ClockStatus.INVALID_NO_ACTIVE_ZONE);
        }

        @Test
        @DisplayName("Zone after effectiveTo is inactive")
        void zoneAfterEffectiveToIsInactive() {
            ZoneDocument expiredZone = new ZoneDocument("z1", "Expired Zone",
                    new GeoPoint(ZONE_LAT, ZONE_LNG), 200, true,
                    LocalDate.of(2024, 1, 1),
                    LocalDate.of(2024, 12, 31), // expired
                    null);
            SiteDocument site = siteWith(expiredZone);

            GeofenceValidator.ValidationResult result = validator.validate(
                    site, null, defaultAssignment(), INSIDE_LAT, INSIDE_LNG, MONDAY_8AM);

            assertThat(result.status())
                    .isEqualTo(ClockEventDocument.ClockStatus.INVALID_NO_ACTIVE_ZONE);
        }

        @Test
        @DisplayName("Zone with null effectiveTo is permanently active")
        void nullEffectiveToMeansPermanentlyActive() {
            ZoneDocument permanentZone = alwaysActiveZone("z1", true, 200);
            SiteDocument site = siteWith(permanentZone);

            GeofenceValidator.ValidationResult result = validator.validate(
                    site, null, defaultAssignment(), INSIDE_LAT, INSIDE_LNG, MONDAY_8AM);

            assertThat(result.status()).isEqualTo(ClockEventDocument.ClockStatus.VALID);
        }
    }

    // -------------------------------------------------------------------------
    // Haversine distance
    // -------------------------------------------------------------------------

    @Nested
    @DisplayName("Haversine distance calculation")
    class HaversineDistance {

        @Test
        @DisplayName("Distance from a point to itself is zero")
        void samePointIsZeroDistance() {
            double distance = validator.haversineMetres(ZONE_LAT, ZONE_LNG, ZONE_LAT, ZONE_LNG);
            assertThat(distance).isEqualTo(0.0);
        }

        @Test
        @DisplayName("Known distance between two Johannesburg coordinates is accurate")
        void knownDistanceIsAccurate() {
            // Sandton City to OR Tambo Airport — haversine gives ~19.2km
            double distance = validator.haversineMetres(-26.1072, 28.0567, -26.1392, 28.2460);
            assertThat(distance).isCloseTo(19_200, within(1_000.0));
        }

        @Test
        @DisplayName("Distance is symmetric — A to B equals B to A")
        void distanceIsSymmetric() {
            double ab = validator.haversineMetres(ZONE_LAT, ZONE_LNG, INSIDE_LAT, INSIDE_LNG);
            double ba = validator.haversineMetres(INSIDE_LAT, INSIDE_LNG, ZONE_LAT, ZONE_LNG);
            assertThat(ab).isCloseTo(ba, within(0.001));
        }
    }
}
