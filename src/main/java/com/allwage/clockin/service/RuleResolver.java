package com.allwage.clockin.service;

import com.allwage.clockin.model.EmployeeDocument;
import com.allwage.clockin.model.TeamDocument;
import com.allwage.clockin.model.SiteDocument;
import com.allwage.clockin.model.value.EffectiveRules;
import com.allwage.clockin.model.value.OperatingHours;
import com.allwage.clockin.model.value.RuleOverrides;
import org.springframework.stereotype.Component;

import java.time.LocalTime;
import java.time.ZonedDateTime;

/**
 * Resolves the effective validation rules for a specific (employee, site, timestamp) tuple
 * by merging three layers of configuration: Site → Team → Employee.
 *
 * Merge semantics: field-by-field, most specific non-null value wins.
 * null in an override means "inherit from parent", not "no value".
 *
 * The result is an EffectiveRules record with no nulls — ready to use directly
 * in GeofenceValidator without any further null checking.
 */
@Component
public class RuleResolver {

    // System-level fallback defaults used when no rule at any level sets a field.
    private static final int DEFAULT_TOLERANCE_METRES = 20;
    private static final int DEFAULT_STRICT_MODE_TOLERANCE_METRES = 10;
    private static final boolean DEFAULT_APPROVAL_REQUIRED = false;

    /**
     * Resolves the effective rules for a clock event.
     *
     * @param site      The site document containing defaultRules as the base layer.
     * @param team      The employee's team at this site. null if the employee has no team —
     *                  the team layer is skipped and resolution falls back directly to site defaults.
     * @param assignment The employee's site assignment containing their individual overrides.
     * @param eventTime  The timestamp of the clock event, used to determine whether
     *                   strict mode is active at the moment of the clock-in.
     * @return Fully resolved EffectiveRules with no null fields, snapshotted for the event.
     */
    public EffectiveRules resolve(
            SiteDocument site,
            TeamDocument team,
            EmployeeDocument.SiteAssignment assignment,
            ZonedDateTime eventTime
    ) {
        RuleOverrides siteRules = site.defaultRules();
        RuleOverrides teamRules = team != null ? team.ruleOverrides() : null;
        RuleOverrides empRules  = assignment != null ? assignment.ruleOverrides() : null;

        // Field-by-field merge: most specific non-null wins
        int baseTolerance = firstNonNull(
                empRules  != null ? empRules.toleranceMetres()  : null,
                teamRules != null ? teamRules.toleranceMetres() : null,
                siteRules != null ? siteRules.toleranceMetres() : null,
                DEFAULT_TOLERANCE_METRES
        );

        // strictModeHours cannot use firstNonNull because null is its valid resolved value
        // (meaning: no strict mode configured at any level). firstNonNull throws when all
        // candidates are null, which is the expected case for sites without strict mode.
        OperatingHours strictModeHours =
                (empRules  != null && empRules.strictModeHours()  != null) ? empRules.strictModeHours()  :
                (teamRules != null && teamRules.strictModeHours() != null) ? teamRules.strictModeHours() :
                (siteRules != null)                                         ? siteRules.strictModeHours() : null;

        int strictModeTolerance = firstNonNull(
                empRules  != null ? empRules.strictModeToleranceMetres()  : null,
                teamRules != null ? teamRules.strictModeToleranceMetres() : null,
                siteRules != null ? siteRules.strictModeToleranceMetres() : null,
                DEFAULT_STRICT_MODE_TOLERANCE_METRES
        );

        boolean approvalRequired = firstNonNull(
                empRules  != null ? empRules.approvalRequired()  : null,
                teamRules != null ? teamRules.approvalRequired() : null,
                siteRules != null ? siteRules.approvalRequired() : null,
                DEFAULT_APPROVAL_REQUIRED
        );

        // Determine if strict mode applies at the event time
        boolean strictModeActive = strictModeHours != null
                && isTimeInWindow(eventTime.toLocalTime(), strictModeHours);

        // Strict mode tolerance replaces base tolerance entirely — it does not stack
        int effectiveTolerance = strictModeActive ? strictModeTolerance : baseTolerance;

        String resolvedFrom = determineResolvedFrom(empRules, teamRules);

        return new EffectiveRules(effectiveTolerance, strictModeActive, approvalRequired, resolvedFrom);
    }

    /**
     * Returns the first non-null value from the provided candidates, in order.
     * The final argument acts as the guaranteed fallback — should never be null
     * for primitive-backed types (Integer, Boolean).
     *
     * @param candidates Values in priority order (most specific first).
     * @return The first non-null candidate.
     */
    @SafeVarargs
    private <T> T firstNonNull(T... candidates) {
        for (T candidate : candidates) {
            if (candidate != null) return candidate;
        }
        // Should never reach here if the final candidate (system default) is non-null
        throw new IllegalStateException("No non-null value found — system defaults must be non-null");
    }

    /**
     * Determines whether the given time falls within the operating hours window.
     * Handles midnight-spanning windows correctly.
     *
     * For a normal window (start <= end):   time must be >= start AND <= end
     * For a midnight-spanning window (start > end): time must be >= start OR <= end
     *
     * Example midnight span: startTime=22:00, endTime=06:00
     *   - 23:00 → valid (>= 22:00)
     *   - 02:00 → valid (<= 06:00)
     *   - 10:00 → invalid
     *
     * @param time   The local time to check.
     * @param window The operating hours window.
     * @return true if time falls within the window.
     */
    boolean isTimeInWindow(LocalTime time, OperatingHours window) {
        LocalTime start = window.startTime();
        LocalTime end   = window.endTime();

        if (!start.isAfter(end)) {
            // Normal window: e.g. 06:00–18:00
            return !time.isBefore(start) && !time.isAfter(end);
        } else {
            // Midnight-spanning window: e.g. 22:00–06:00
            return !time.isBefore(start) || !time.isAfter(end);
        }
    }

    /**
     * Determines which hierarchy level contributed the most specific override.
     * Used to populate EffectiveRules.resolvedFrom for audit trail transparency.
     *
     * "Most specific" means: the deepest level that had at least one non-null field.
     *
     * @param empRules  Employee-level overrides (may be null).
     * @param teamRules Team-level overrides (may be null).
     * @return A string label indicating the highest-specificity contributing level.
     */
    private String determineResolvedFrom(RuleOverrides empRules, RuleOverrides teamRules) {
        if (hasAnyNonNullField(empRules))  return "EMPLOYEE_OVERRIDE";
        if (hasAnyNonNullField(teamRules)) return "TEAM_OVERRIDE";
        return "SITE_DEFAULT";
    }

    /**
     * Returns true if the given RuleOverrides has at least one non-null field.
     * A RuleOverrides with all nulls contributes nothing to the merge.
     *
     * @param overrides The overrides to inspect. null-safe — returns false if null.
     * @return true if any field is non-null.
     */
    private boolean hasAnyNonNullField(RuleOverrides overrides) {
        if (overrides == null) return false;
        return overrides.toleranceMetres()          != null
            || overrides.strictModeHours()          != null
            || overrides.strictModeToleranceMetres() != null
            || overrides.approvalRequired()          != null;
    }
}
