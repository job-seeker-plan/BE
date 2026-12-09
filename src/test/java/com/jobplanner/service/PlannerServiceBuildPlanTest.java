package com.jobplanner.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.jobplanner.model.EmploymentStatus;
import com.jobplanner.model.FinanceTransaction;
import com.jobplanner.model.FinanceTransactionType;
import com.jobplanner.model.PlanAnalysis;
import com.jobplanner.model.UserProfile;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** buildPlan 전체(AI 응답 파싱 + 현금흐름 + JSON 직렬화)가 예외 없이 새 필드를 채우는지 확인. */
class PlannerServiceBuildPlanTest {
    @Test
    void buildPlanFillsNewFieldsAndSerializesToSnakeCaseJson() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        YearMonth thisMonth = YearMonth.from(today);
        List<FinanceTransaction> ledger = new ArrayList<>();
        for (int back = 4; back >= 1; back--) {
            YearMonth m = thisMonth.minusMonths(back);
            ledger.add(new FinanceTransaction("i" + back, "u", m.atDay(5), FinanceTransactionType.income, "salary", 940_000L + back * 30_000L, "", true));
            ledger.add(new FinanceTransaction("e" + back, "u", m.atDay(6), FinanceTransactionType.expense, "food", 900_000L, "스터디카페", true));
        }
        ledger.add(new FinanceTransaction("c1", "u", today.withDayOfMonth(1), FinanceTransactionType.expense, "other", 120_000L, "스터디카페 월 이용권", true));

        PlannerStore store = mock(PlannerStore.class);
        AiClient ai = mock(AiClient.class);
        YouthPolicyClient policy = mock(YouthPolicyClient.class);
        when(store.listTransactions(anyString())).thenReturn(ledger);
        when(store.listEvents(anyString())).thenReturn(List.of());
        when(ai.predictSpending(anyString(), anyList())).thenReturn(Map.of(
                "predicted_next_spend", 960_000,
                "recent_average_spend", 980_000,
                "feature_importance", List.of(Map.of("feature", "level", "description", "최근 3개월 평균 지출 98만원", "impact_won", -19000, "direction", "decrease")),
                "personal_baseline_spend", 970_000,
                "category_comparison", List.of(Map.of("category", "other", "label", "기타", "average_won", 126000, "current_won", 170000, "status", "up")),
                "current_month_estimated", true));
        when(ai.buildFinancialGuide(any(), any(), any(Long.class), any(), any(Long.class), any())).thenThrow(new RuntimeException("no rag"));

        PlannerService service = new PlannerService(store, ai, policy);
        String target = thisMonth.plusMonths(3).toString();
        PlanAnalysis plan = service.buildPlan(new UserProfile("u", 439_000L, 2_150_000L, 25, "경기", EmploymentStatus.values()[0], 2_150_000L, target));

        assertEquals(1_000_000L, plan.expectedMonthlyIncome());  // 최근 3개월 평균(1,030,000 / 1,000,000 / 970,000)
        assertEquals("ledger", plan.incomeSource());
        assertEquals(4, plan.monthlyCashFlows().size());
        assertFalse(plan.pastBalances().isEmpty());
        assertEquals(4, plan.balanceBands().size());
        assertEquals("기타", plan.categoryComparison().getFirst().label());
        // 이번 달 큰 지출: 12만원 스터디카페(메모 그대로), 변동 없는 수입이라 안내 없음
        assertEquals("스터디카페 월 이용권", plan.bigSpends().getFirst().label());
        assertFalse(plan.incomeVolatile());

        ObjectMapper mapper = new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        String json = mapper.writeValueAsString(plan);
        assertTrue(json.contains("\"past_balances\""));
        assertTrue(json.contains("\"balance_bands\""));
        assertTrue(json.contains("\"expected_monthly_income\":1000000"));
        System.out.println("PLANJSON " + json.substring(0, Math.min(700, json.length())));
    }
}
