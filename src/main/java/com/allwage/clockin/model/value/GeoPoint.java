package com.allwage.clockin.model.value;

/**
 * A geographic coordinate pair. Used for both zone centres and employee GPS locations.
 * South Africa: lat ≈ -22 to -35, lng ≈ 16 to 33.
 */
public record GeoPoint(Double lat, Double lng) {}
