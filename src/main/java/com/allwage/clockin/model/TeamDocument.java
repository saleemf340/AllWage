package com.allwage.clockin.model;

import com.allwage.clockin.model.value.RuleOverrides;

import java.time.ZonedDateTime;

/**
 * A group of employees at a site sharing the same rule overrides.
 * Teams are site-scoped — "Day Shift" at Site A is a different document from Site B.
 * null fields in ruleOverrides inherit from the parent SiteDocument.defaultRules.
 */
public record TeamDocument(
        String id,
        String siteId,
        String name,
        RuleOverrides ruleOverrides,
        ZonedDateTime createdAt
) {}
