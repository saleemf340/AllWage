package com.allwage.clockin.model.value;

/**
 * The configurable validation fields at each level of the Site → Team → Employee hierarchy.
 *
 * null means "inherit from parent" — not "no value". The RuleResolver merges three
 * instances of this record field-by-field, with the most specific non-null value winning.
 * Boxed types (Integer, Boolean) are intentional — primitives cannot be null.
 */
public record RuleOverrides(
        /** Buffer added to zone radius in metres. null = inherit. */
        Integer toleranceMetres,

        /** If set, stricter tolerance applies during this window. null = no strict mode. */
        OperatingHours strictModeHours,

        /** Tolerance used during strict mode. Replaces base tolerance, does not stack. null = inherit. */
        Integer strictModeToleranceMetres,

        /** If true, clock-ins outside the primary zone need manager approval. null = inherit. */
        Boolean approvalRequired
) {}
