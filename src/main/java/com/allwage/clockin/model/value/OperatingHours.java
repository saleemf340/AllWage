package com.allwage.clockin.model.value;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.Set;

/**
 * Defines when a geofence zone is active: which days and between which times.
 * Midnight-spanning windows are supported (e.g. startTime=22:00, endTime=06:00).
 * Handled in GeofenceValidator.isTimeInWindow().
 */
public record OperatingHours(Set<DayOfWeek> days, LocalTime startTime, LocalTime endTime) {}
