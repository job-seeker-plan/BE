package com.jobplanner.model;

/** 이번 달 항목별 비교에서 "무슨 지출 때문인지" 보여주기 위한 큰 거래 한 건. */
public record SpendHighlight(
        String date,
        String label,
        long amount
) {
}
