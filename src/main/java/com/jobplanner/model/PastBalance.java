package com.jobplanner.model;

/** 가계부로 복원한 과거 월말 잔액(실제 기록 기반). */
public record PastBalance(
        String month,
        long closingCash
) {
}
