package com.jobplanner.service;

import com.jobplanner.model.FinanceTransaction;
import com.jobplanner.model.FinanceTransactionType;
import com.jobplanner.model.JobEvent;
import com.jobplanner.model.JobEventType;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CashFlowProjectorTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);

    private static FinanceTransaction tx(String date, FinanceTransactionType type, long amount) {
        return new FinanceTransaction("t", "u", LocalDate.parse(date), type, "food", amount, "", true);
    }

    private static List<FinanceTransaction> demoLedger() throws Exception {
        List<FinanceTransaction> list = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                CashFlowProjectorTest.class.getResourceAsStream("/demo_ledger.csv"), "UTF-8"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] p = line.split(",");
                list.add(new FinanceTransaction("t", "u", LocalDate.parse(p[0]),
                        FinanceTransactionType.valueOf(p[1]), p[2], Long.parseLong(p[3]), "", true));
            }
        }
        return list;
    }

    @Test
    void usesLedgerIncomeAndOnlyRemainingShareOfThisMonth() {
        // 9~11월 수입 100만/100만/100만 -> 가계부 평균 100만(설정값 215만이 아니라). 이번 달(12월)은 이미 40만을 벌고 30만 썼다.
        List<FinanceTransaction> ledger = new ArrayList<>(List.of(
                tx("2026-09-05", FinanceTransactionType.income, 1_000_000), tx("2026-09-06", FinanceTransactionType.expense, 900_000),
                tx("2026-10-05", FinanceTransactionType.income, 1_000_000), tx("2026-10-06", FinanceTransactionType.expense, 900_000),
                tx("2026-11-05", FinanceTransactionType.income, 1_000_000), tx("2026-11-06", FinanceTransactionType.expense, 900_000),
                tx("2026-12-02", FinanceTransactionType.income, 400_000), tx("2026-12-03", FinanceTransactionType.expense, 300_000)));
        CashFlowProjector.Projection p = CashFlowProjector.project(TODAY, 500_000, 2_150_000, ledger, List.of(), 900_000, "2027-02");

        assertEquals("ledger", p.incomeSource());
        assertEquals(1_000_000, p.expectedMonthlyIncome());
        assertEquals(3, p.flows().size()); // 12, 1, 2월
        // 12월: 남은 수입 60만 - 남은 지출 60만 = 0 -> 50만 그대로
        assertEquals(500_000, p.flows().get(0).closingCash());
        // 이후 매달 +100만 -90만 = +10만
        assertEquals(600_000, p.flows().get(1).closingCash());
        assertEquals(700_000, p.flows().get(2).closingCash());
        // 과거 복원: 12월 순흐름(+10만)을 빼면 11월 말 40만, 11월 순흐름(+10만)을 빼면 10월 말 30만
        assertEquals("2026-11", p.pastBalances().getLast().month());
        assertEquals(400_000, p.pastBalances().getLast().closingCash());
        assertEquals(300_000, p.pastBalances().get(p.pastBalances().size() - 2).closingCash());
    }

    @Test
    void fallsBackToProfileIncomeWhenLedgerIsShortAndBlendsInBetween() {
        CashFlowProjector.Projection none = CashFlowProjector.project(TODAY, 0, 2_000_000, List.of(), List.of(), 0, "2027-01");
        assertEquals("profile", none.incomeSource());
        assertEquals(2_000_000, none.expectedMonthlyIncome());
        assertTrue(none.bands().isEmpty());

        List<FinanceTransaction> oneMonth = List.of(tx("2026-11-05", FinanceTransactionType.income, 1_000_000));
        CashFlowProjector.Projection blend = CashFlowProjector.project(TODAY, 0, 2_000_000, oneMonth, List.of(), 0, "2027-01");
        assertEquals("blend", blend.incomeSource());
        // 가계부 1개월치 = 1/3 신뢰 -> 100만*1/3 + 200만*2/3
        assertEquals(1_666_667, blend.expectedMonthlyIncome());
    }

    @Test
    void ignoresFutureDatedTransactionsAndCountsOnlyUpcomingEventsThisMonth() {
        List<FinanceTransaction> ledger = List.of(tx("2026-12-27", FinanceTransactionType.expense, 5_000_000));
        List<JobEvent> events = List.of(
                new JobEvent("e1", "u", "지난 면접", JobEventType.interview, LocalDate.of(2026, 12, 5), 50_000, "", null),
                new JobEvent("e2", "u", "다가오는 시험", JobEventType.language_test, LocalDate.of(2026, 12, 20), 80_000, "", null),
                new JobEvent("e3", "u", "1월 시험", JobEventType.language_test, LocalDate.of(2027, 1, 15), 60_000, "", null));
        CashFlowProjector.Projection p = CashFlowProjector.project(TODAY, 1_000_000, 0, ledger, events, 0, "2027-01");
        assertEquals(80_000, p.flows().get(0).jobEventCost());  // 12월: 이미 지난 면접은 제외
        assertEquals(60_000, p.flows().get(1).jobEventCost());
        assertEquals(920_000, p.flows().get(0).closingCash());  // 미래 날짜 5백만원 지출은 무시
    }

    @Test
    void realisticDemoLedger() throws Exception {
        CashFlowProjector.Projection p = CashFlowProjector.project(TODAY, 439_000, 2_150_000, demoLedger(), List.of(
                new JobEvent("e1", "u", "토익 재응시", JobEventType.language_test, LocalDate.of(2027, 1, 17), 50_000, "", null),
                new JobEvent("e2", "u", "지방 면접", JobEventType.interview, LocalDate.of(2027, 2, 10), 90_000, "", null),
                new JobEvent("e3", "u", "컴활 필기", JobEventType.certificate, LocalDate.of(2027, 3, 7), 19_000, "", null)), 962_000, "2027-03");
        System.out.println("INCOME " + p.expectedMonthlyIncome() + " " + p.incomeSource());
        p.pastBalances().forEach(b -> System.out.println("PAST " + b.month() + " " + b.closingCash()));
        for (int i = 0; i < p.flows().size(); i++) {
            var f = p.flows().get(i);
            var b = p.bands().isEmpty() ? null : p.bands().get(i);
            System.out.println("FLOW " + f.month() + " in=" + f.income() + " out=" + f.predictedSpend() + " ev=" + f.jobEventCost()
                    + " close=" + f.closingCash() + (b == null ? "" : " band=" + b.low() + ".." + b.high()));
        }
        assertEquals("ledger", p.incomeSource());
        assertFalse(p.bands().isEmpty());
        // 불확실성 범위는 멀수록 넓어진다
        long first = p.bands().getFirst().high() - p.bands().getFirst().low();
        long last = p.bands().getLast().high() - p.bands().getLast().low();
        assertTrue(last > first);
    }

    @Test
    void flagsVolatileIncomeOnlyWhenSwingIsLarge() {
        // 수입 100만/100만/100만 -> 안정적(변동 0%): 안내 안 함
        List<FinanceTransaction> steady = List.of(
                tx("2026-09-05", FinanceTransactionType.income, 1_000_000), tx("2026-10-05", FinanceTransactionType.income, 1_000_000),
                tx("2026-11-05", FinanceTransactionType.income, 1_000_000));
        CashFlowProjector.Projection calm = CashFlowProjector.project(TODAY, 0, 0, steady, List.of(), 0, "2027-01");
        assertFalse(calm.incomeVolatile());

        // 수입 30만/130만/80만 -> 평균 80만, 표준편차 50만(약 62%): 안내함, 최소~최대도 함께 전달
        List<FinanceTransaction> swingy = List.of(
                tx("2026-09-05", FinanceTransactionType.income, 300_000), tx("2026-10-05", FinanceTransactionType.income, 1_300_000),
                tx("2026-11-05", FinanceTransactionType.income, 800_000));
        CashFlowProjector.Projection wild = CashFlowProjector.project(TODAY, 0, 0, swingy, List.of(), 0, "2027-01");
        assertTrue(wild.incomeVolatile());
        assertEquals(300_000L, wild.recentIncomeMin());
        assertEquals(1_300_000L, wild.recentIncomeMax());

        // 끝난 달이 1개뿐이면 변동을 판단하지 않는다
        CashFlowProjector.Projection few = CashFlowProjector.project(TODAY, 0, 0,
                List.of(tx("2026-11-05", FinanceTransactionType.income, 800_000)), List.of(), 0, "2027-01");
        assertFalse(few.incomeVolatile());
        assertNull(few.recentIncomeMin());
    }

    @Test
    void excludesOneOffSupportIncomeFromExpectedIncomeButKeepsItInActualBalances() {
        // 9~11월 정기수입 100만씩 + 10월에만 장학금(support) 100만. 앞으로의 월 수입은 100만이어야지 133만이 아니다.
        List<FinanceTransaction> ledger = new ArrayList<>(List.of(
                tx("2026-09-05", FinanceTransactionType.income, 1_000_000),
                tx("2026-10-05", FinanceTransactionType.income, 1_000_000),
                tx("2026-11-05", FinanceTransactionType.income, 1_000_000)));
        ledger.add(new FinanceTransaction("s", "u", LocalDate.parse("2026-10-15"), FinanceTransactionType.income, "support", 1_000_000, "", true));
        CashFlowProjector.Projection p = CashFlowProjector.project(TODAY, 3_000_000, 0, ledger, List.of(), 0, "2027-01");
        assertEquals(1_000_000L, p.expectedMonthlyIncome());
        assertFalse(p.incomeVolatile());
        // 과거 실제 잔액에는 장학금이 들어 있다: 11월 말 300만(=오늘), 10월 말 200만(11월 +100만), 9월 말 0 (10월 +200만)
        assertEquals(3_000_000L, p.pastBalances().getLast().closingCash());
        assertEquals(2_000_000L, p.pastBalances().get(p.pastBalances().size() - 2).closingCash());
        assertEquals(0L, p.pastBalances().get(p.pastBalances().size() - 3).closingCash());
    }
}
