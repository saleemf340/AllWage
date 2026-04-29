package com.allwage.clockin.model;

import com.allwage.clockin.model.value.RuleOverrides;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * An employee with their site assignments and per-site rule overrides.
 * Site assignments are embedded because they are always needed together
 * and an employee typically has 1–3 assignments.
 */
public record EmployeeDocument(
        String id,
        String name,
        String whatsappNumber,
        List<SiteAssignment> siteAssignments,
        ZonedDateTime createdAt
) {
    /**
     * Ties an employee to a site, with optional team membership and
     * individual rule overrides. null fields in ruleOverrides inherit
     * from the team (or site if no team assigned).
     */
    public record SiteAssignment(
            String siteId,
            /** null if the employee has no team at this site — rule resolution skips the team layer. */
            String teamId,
            RuleOverrides ruleOverrides
    ) {}
}
