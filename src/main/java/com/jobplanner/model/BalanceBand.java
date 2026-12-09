package com.jobplanner.model;

/** 예상 월말 잔액의 불확실성 범위(낙관~비관). 수입/지출이 달마다 흔들린 폭에서 계산한다. */
public record BalanceBand(
        String month,
        long low,
        long high
) {
}
