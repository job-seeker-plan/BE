package com.jobplanner.model;

import java.util.List;

public record CategoryComparison(
        String category,
        String label,
        long averageWon,
        long currentWon,
        String status,
        List<SpendHighlight> highlights
) {
}
