package com.jobplanner.model;

public record SpendingImpact(
        String feature,
        String description,
        long impactWon,
        String direction
) {
}
