package com.jobplanner.model;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;

public record FinancialRecord(
        String userId,
        @Pattern(regexp = "\\d{4}-\\d{2}") String month,
        @Min(0) long spend,
        @Min(0) long bill,
        @Min(0) long balance,
        Integer creditScore,
        @Min(0) long income,
        // AI 학습데이터(AI Hub 카드데이터)의 업종별 이용금액 컬럼과 매칭되는 카테고리별 지출.
        // 가계부 카테고리(food/transport/housing/communication/shopping/leisure/other) ->
        // 학습데이터 5개 컬럼(식비/교통/납부/쇼핑/여가) 매핑. "기타"는 대응되는 학습 컬럼이
        // 없어 억지로 끼워맞추지 않고 비워 둔다(PlannerService.monthlyRecordsFromTransactions 참고).
        @Min(0) long diningSpend,
        @Min(0) long transportSpend,
        @Min(0) long paymentSpend,
        @Min(0) long shoppingSpend,
        @Min(0) long leisureSpend
) {
}

