package com.jobplanner.model;

import java.util.List;

public record PlanAnalysis(
        long predictedNextSpend,
        long recentAverageSpend,
        long spendDelta,
        double spendDeltaRate,
        Double monthsUntilShortage,
        String shortageMonth,
        long targetMonthBalance,
        long targetShortageAmount,
        long recommendedMonthlySpendLimit,
        String status,
        List<MonthlyCashFlow> monthlyCashFlows,
        String guide,
        boolean guidePersonalized,
        int guideContextCount,
        List<SpendingImpact> spendingImpacts,
        Long personalBaselineSpend,
        List<CategoryComparison> categoryComparison,
        boolean currentMonthEstimated,
        long expectedMonthlyIncome,
        String incomeSource,
        List<PastBalance> pastBalances,
        List<BalanceBand> balanceBands,
        Long recentIncomeMin,
        Long recentIncomeMax,
        boolean incomeVolatile,
        List<SpendHighlight> bigSpends
) {
}

