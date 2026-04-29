package com.allwage.clockin.service;

import com.allwage.clockin.model.EmployeeDocument;
import com.allwage.clockin.model.SiteDocument;
import com.allwage.clockin.model.TeamDocument;
import com.allwage.clockin.model.value.EffectiveRules;
import com.allwage.clockin.model.value.OperatingHours;
import com.allwage.clockin.model.value.RuleOverrides;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RuleResolverTest {

    private RuleResolver resolver;

    // Fixed event time: Monday 08:00 SAST — within normal business hours
    private static final ZonedDateTime MONDAY_8AM =
            ZonedDateTime.parse("2025-04-28T08:00:00+02:00");

    // Monday 23:00 SAST — within a midnight-spanning strict mode window
    private static final ZonedDateTime MONDAY_11PM =
            ZonedDateTime.parse("2025-04-28T23:00:00+02:00");

    // Tuesday 03:00 SAST — after midnight, still within a 22:00–06:00 window
    private static final ZonedDateTime TUESDAY_3AM =
            ZonedDateTime.parse("2025-04-29T03:00:00+02:00");

    @BeforeEach
    void setUp() {
        resolver = new RuleResolver();
    }

    // -------------------------------------------------------------------------
    // Helpers to build test fixtures cleanly
    // -------------------------------------------------------------------------

    private SiteDocument siteWith(int tolerance) {
        return new SiteDocument("site-1", "Test Site",
                new RuleOverrides(tolerance, null, 10, false),
                List.of(), null, null);
    }

    private TeamDocument teamWith(Integer tolerance, Boolean approvalRequired) {
        return new TeamDocument("team-1", "site-1", "Test Team",
                new RuleOverrides(tolerance, null, null, approvalRequired), null);
    }

    private TeamDocument teamWithStrictMode(OperatingHours strictHours, Integer strictTolerance) {
        return new TeamDocument("team-1", "site-1", "Test Team",
                new RuleOverrides(null, strictHours, strictTolerance, null), null);
    }

    private EmployeeDocument.SiteAssignment assignmentWith(Integer tolerance) {
        return new EmployeeDocument.SiteAssignment("site-1", "team-1",
                new RuleOverrides(tolerance, null, null, null));
    }

    private EmployeeDocument.SiteAssignment emptyAssignment() {
        return new EmployeeDocument.SiteAssignment("site-1", null,
                new RuleOverrides(null, null, null, null));
    }

    private OperatingHours alwaysOn() {
        return new OperatingHours(
                Set.of(DayOfWeek.values()),
                LocalTime.of(0, 0),
                LocalTime.of(23, 59)
        );
    }

    private OperatingHours nightShift() {
        // 22:00–06:00 — midnight-spanning window
        return new OperatingHours(
                Set.of(DayOfWeek.values()),
                LocalTime.of(22, 0),
                LocalTime.of(6, 0)
        );
    }

    // -------------------------------------------------------------------------
    // Hierarchy resolution
    // -------------------------------------------------------------------------

    @Nested
    @DisplayName("Rule hierarchy merge")
    class HierarchyMerge {

        @Test
        @DisplayName("Uses site default when no team or employee overrides exist")
        void useSiteDefault() {
            EffectiveRules rules = resolver.resolve(
                    siteWith(30), null, emptyAssignment(), MONDAY_8AM);

            assertThat(rules.toleranceMetres()).isEqualTo(30);
            assertThat(rules.resolvedFrom()).isEqualTo("SITE_DEFAULT");
        }

        @Test
        @DisplayName("Team override wins over site default")
        void teamOverrideWinsOverSite() {
            EffectiveRules rules = resolver.resolve(
                    siteWith(30), teamWith(45, null), emptyAssignment(), MONDAY_8AM);

            assertThat(rules.toleranceMetres()).isEqualTo(45);
            assertThat(rules.resolvedFrom()).isEqualTo("TEAM_OVERRIDE");
        }

        @Test
        @DisplayName("Employee override wins over team and site")
        void employeeOverrideWinsOverAll() {
            EffectiveRules rules = resolver.resolve(
                    siteWith(30), teamWith(45, null), assignmentWith(50), MONDAY_8AM);

            assertThat(rules.toleranceMetres()).isEqualTo(50);
            assertThat(rules.resolvedFrom()).isEqualTo("EMPLOYEE_OVERRIDE");
        }

        @Test
        @DisplayName("Employee null field inherits from team, not site")
        void employeeNullInheritsFromTeam() {
            // Employee has no tolerance override → should get team's 45m, not site's 30m
            EffectiveRules rules = resolver.resolve(
                    siteWith(30), teamWith(45, null), emptyAssignment(), MONDAY_8AM);

            assertThat(rules.toleranceMetres()).isEqualTo(45);
        }

        @Test
        @DisplayName("Employee approval null inherits from team approval=true")
        void approvalInheritedFromTeam() {
            EffectiveRules rules = resolver.resolve(
                    siteWith(30), teamWith(null, true), emptyAssignment(), MONDAY_8AM);

            assertThat(rules.approvalRequired()).isTrue();
        }

        @Test
        @DisplayName("No team assigned — falls back directly from employee to site")
        void noTeamFallsBackToSite() {
            // No team (null) — employee has no override — should use site's 30m
            EffectiveRules rules = resolver.resolve(
                    siteWith(30), null, emptyAssignment(), MONDAY_8AM);

            assertThat(rules.toleranceMetres()).isEqualTo(30);
            assertThat(rules.resolvedFrom()).isEqualTo("SITE_DEFAULT");
        }

        @Test
        @DisplayName("Falls back to system defaults when all levels have null fields")
        void systemDefaultsUsedWhenAllNull() {
            SiteDocument siteWithNulls = new SiteDocument("site-1", "Test Site",
                    new RuleOverrides(null, null, null, null),
                    List.of(), null, null);

            EffectiveRules rules = resolver.resolve(
                    siteWithNulls, null, emptyAssignment(), MONDAY_8AM);

            assertThat(rules.toleranceMetres()).isEqualTo(20);         // system default
            assertThat(rules.approvalRequired()).isFalse();             // system default
        }

        @Test
        @DisplayName("Fields resolve independently — toleranceMetres from employee, approvalRequired from team")
        void fieldsResolveIndependently() {
            // Employee overrides toleranceMetres=50 but not approvalRequired
            // Team sets approvalRequired=true but not toleranceMetres
            EffectiveRules rules = resolver.resolve(
                    siteWith(30), teamWith(null, true), assignmentWith(50), MONDAY_8AM);

            assertThat(rules.toleranceMetres()).isEqualTo(50);    // from employee
            assertThat(rules.approvalRequired()).isTrue();         // from team
        }
    }

    // -------------------------------------------------------------------------
    // Strict mode
    // -------------------------------------------------------------------------

    @Nested
    @DisplayName("Strict mode activation")
    class StrictMode {

        @Test
        @DisplayName("Strict mode applies when event time is within strict mode hours")
        void strictModeActiveWithinWindow() {
            TeamDocument team = teamWithStrictMode(alwaysOn(), 10);

            EffectiveRules rules = resolver.resolve(
                    siteWith(50), team, emptyAssignment(), MONDAY_8AM);

            assertThat(rules.strictModeActive()).isTrue();
            assertThat(rules.toleranceMetres()).isEqualTo(10); // strict replaces base
        }

        @Test
        @DisplayName("Strict mode does NOT apply when event time is outside strict mode hours")
        void strictModeInactiveOutsideWindow() {
            // Strict mode only 22:00–23:00, event is at 08:00
            OperatingHours narrowWindow = new OperatingHours(
                    Set.of(DayOfWeek.values()),
                    LocalTime.of(22, 0),
                    LocalTime.of(23, 0)
            );
            TeamDocument team = teamWithStrictMode(narrowWindow, 10);

            EffectiveRules rules = resolver.resolve(
                    siteWith(50), team, emptyAssignment(), MONDAY_8AM);

            assertThat(rules.strictModeActive()).isFalse();
            assertThat(rules.toleranceMetres()).isEqualTo(50); // base tolerance used
        }

        @Test
        @DisplayName("Strict mode tolerance replaces base tolerance — does not stack")
        void strictModeReplacesNotStacks() {
            // Base tolerance = 50m, strict tolerance = 10m
            // Result should be 10m, not 60m
            TeamDocument team = teamWithStrictMode(alwaysOn(), 10);

            EffectiveRules rules = resolver.resolve(
                    siteWith(50), team, emptyAssignment(), MONDAY_8AM);

            assertThat(rules.toleranceMetres()).isEqualTo(10);
            assertThat(rules.toleranceMetres()).isNotEqualTo(60);
        }

        @Test
        @DisplayName("Strict mode tolerance inherits through hierarchy")
        void strictModeToleranceInheritsFromTeam() {
            // Employee has no strictModeToleranceMetres override
            // Team's strictModeToleranceMetres=10 should apply
            TeamDocument team = teamWithStrictMode(alwaysOn(), 10);

            EffectiveRules rules = resolver.resolve(
                    siteWith(50), team, emptyAssignment(), MONDAY_8AM);

            assertThat(rules.toleranceMetres()).isEqualTo(10);
        }

        @Test
        @DisplayName("No strict mode hours — strict mode never active regardless of time")
        void noStrictModeHoursNeverActive() {
            // Team has no strictModeHours set
            EffectiveRules rules = resolver.resolve(
                    siteWith(30), teamWith(null, null), emptyAssignment(), MONDAY_11PM);

            assertThat(rules.strictModeActive()).isFalse();
            assertThat(rules.toleranceMetres()).isEqualTo(30);
        }
    }

    // -------------------------------------------------------------------------
    // Midnight-spanning windows
    // -------------------------------------------------------------------------

    @Nested
    @DisplayName("Midnight-spanning time windows")
    class MidnightSpanning {

        @Test
        @DisplayName("Time after start (22:00) is within a 22:00–06:00 window")
        void timeAfterStartIsInMidnightWindow() {
            TeamDocument team = teamWithStrictMode(nightShift(), 5);

            EffectiveRules rules = resolver.resolve(
                    siteWith(50), team, emptyAssignment(), MONDAY_11PM); // 23:00

            assertThat(rules.strictModeActive()).isTrue();
        }

        @Test
        @DisplayName("Time before end (03:00) is within a 22:00–06:00 window")
        void timeBeforeEndIsInMidnightWindow() {
            TeamDocument team = teamWithStrictMode(nightShift(), 5);

            EffectiveRules rules = resolver.resolve(
                    siteWith(50), team, emptyAssignment(), TUESDAY_3AM); // 03:00

            assertThat(rules.strictModeActive()).isTrue();
        }

        @Test
        @DisplayName("Time in the middle of the day (12:00) is NOT in a 22:00–06:00 window")
        void middayIsNotInMidnightWindow() {
            ZonedDateTime midday = ZonedDateTime.parse("2025-04-28T12:00:00+02:00");
            TeamDocument team = teamWithStrictMode(nightShift(), 5);

            EffectiveRules rules = resolver.resolve(
                    siteWith(50), team, emptyAssignment(), midday);

            assertThat(rules.strictModeActive()).isFalse();
        }
    }
}
