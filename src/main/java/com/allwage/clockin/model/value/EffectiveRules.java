package com.allwage.clockin.model.value;

/**
 * The fully resolved rules applied to a specific clock event, after merging
 * the Site → Team → Employee hierarchy. Snapshotted into ClockEventDocument
 * at the moment of the clock-in so future rule changes cannot alter history.
 */
public record EffectiveRules(
        int toleranceMetres,
        boolean strictModeActive,
        boolean approvalRequired,
        /** Which hierarchy level contributed the most specific override: SITE_DEFAULT, TEAM_OVERRIDE, EMPLOYEE_OVERRIDE */
        String resolvedFrom
) {}
