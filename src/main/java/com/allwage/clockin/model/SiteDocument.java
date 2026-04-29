package com.allwage.clockin.model;

import com.allwage.clockin.model.value.RuleOverrides;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * A job site with its geofence zones and baseline validation rules.
 *
 * Zones are embedded (not a separate collection) because every clock-in
 * validation needs them together. defaultRules is the base of the
 * Site → Team → Employee hierarchy — null fields here fall back to system defaults.
 */
public record SiteDocument(
        String id,
        String name,
        RuleOverrides defaultRules,
        List<ZoneDocument> zones,
        ZonedDateTime createdAt,
        ZonedDateTime updatedAt
) {}
