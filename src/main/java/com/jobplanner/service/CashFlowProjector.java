package com.jobplanner.service;

import com.jobplanner.model.BalanceBand;
import com.jobplanner.model.FinanceTransaction;
import com.jobplanner.model.FinanceTransactionType;
import com.jobplanner.model.JobEvent;
import com.jobplanner.model.MonthlyCashFlow;
import com.jobplanner.model.PastBalance;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 월별 예상 잔액 계산 (순수 계산, 스프링/DB 의존 없음).
 *
 * 설계 원칙
 * - 가계부(실제 기록)가 메인이다. 월수입은 가계부의 "끝난 달" 최근 평균을 쓰고, 기록이 모자라면
 *   프로필 설정값으로 보충한다(기록 개수 n/3 만큼만 가계부를 신뢰).
 * - 이번 달은 이미 지난 날짜를 또 계산하지 않도록 "남은 몫"만 반영한다.
 * - 과거는 오늘 잔액에서 가계부 순흐름을 거꾸로 빼서 복원한다.
 * - 미래 잔액에는 수입/지출이 달마다 흔들린 폭(표준편차)으로 불확실성 범위를 붙인다.
 */
public final class CashFlowProjector {
    /** 수입 평균과 변동폭을 계산할 때 보는 최근 "끝난 달" 개수. */
    static final int LOOKBACK_MONTHS = 3;
    /** 월 수입의 (표준편차 / 평균)이 이 값 이상이면 "수입이 들쭉날쭉하다"고 안내한다. 판단 기준값이라 필요하면 조정. */
    static final double VOLATILE_INCOME_RATIO = 0.30;
    /** 매달 오지 않는 일회성 수입 카테고리(장학금·지원금 등). 앞으로의 월 수입 예상에서는 뺀다(실제 잔액에는 그대로 반영). */
    static final java.util.Set<String> ONE_OFF_INCOME_CATEGORIES = java.util.Set.of("support");

    private CashFlowProjector() {
    }

    public record Projection(
            List<MonthlyCashFlow> flows,
            List<PastBalance> pastBalances,
            List<BalanceBand> bands,
            long expectedMonthlyIncome,
            String incomeSource,
            Long recentIncomeMin,
            Long recentIncomeMax,
            boolean incomeVolatile
    ) {
    }

    /** income = 모든 수입(실제 잔액 복원용), recurringIncome = 매달 들어오는 수입만(예상 수입 계산용, 일회성 지원금 제외). */
    private record Totals(long income, long recurringIncome, long spend) {
    }

    public static Projection project(
            LocalDate today,
            long availableCash,
            long profileMonthlyIncome,
            List<FinanceTransaction> transactions,
            List<JobEvent> events,
            long predictedSpend,
            String targetMonth
    ) {
        YearMonth thisMonth = YearMonth.from(today);
        Map<YearMonth, Totals> totals = monthlyTotals(transactions, today);

        List<YearMonth> completed = totals.keySet().stream().filter(month -> month.isBefore(thisMonth)).toList();
        List<YearMonth> recent = completed.subList(Math.max(0, completed.size() - LOOKBACK_MONTHS), completed.size());

        long ledgerAverageIncome = recent.isEmpty() ? 0 : Math.round(recent.stream().mapToLong(m -> totals.get(m).recurringIncome()).average().orElse(0));
        long expectedIncome;
        String source;
        if (recent.size() >= LOOKBACK_MONTHS) {
            expectedIncome = ledgerAverageIncome;
            source = "ledger";
        } else if (!recent.isEmpty()) {
            double weight = recent.size() / (double) LOOKBACK_MONTHS;
            expectedIncome = Math.round(ledgerAverageIncome * weight + profileMonthlyIncome * (1 - weight));
            source = "blend";
        } else {
            expectedIncome = profileMonthlyIncome;
            source = "profile";
        }

        double monthlySd = 0;
        Long incomeMin = null;
        Long incomeMax = null;
        boolean incomeVolatile = false;
        if (recent.size() >= 2) {
            double incomeSd = sampleSd(recent.stream().mapToDouble(m -> totals.get(m).recurringIncome()).toArray());
            double spendSd = sampleSd(recent.stream().mapToDouble(m -> totals.get(m).spend()).toArray());
            monthlySd = Math.sqrt(incomeSd * incomeSd + spendSd * spendSd);
            incomeMin = recent.stream().mapToLong(m -> totals.get(m).recurringIncome()).min().orElse(0);
            incomeMax = recent.stream().mapToLong(m -> totals.get(m).recurringIncome()).max().orElse(0);
            incomeVolatile = ledgerAverageIncome > 0 && incomeSd / ledgerAverageIncome >= VOLATILE_INCOME_RATIO;
        }

        Totals soFar = totals.getOrDefault(thisMonth, new Totals(0, 0, 0));
        List<MonthlyCashFlow> flows = new ArrayList<>();
        List<BalanceBand> bands = new ArrayList<>();
        long cash = availableCash;
        List<String> months = monthRange(thisMonth, targetMonth);
        for (int index = 0; index < months.size(); index++) {
            String month = months.get(index);
            YearMonth ym = YearMonth.parse(month);
            boolean current = ym.equals(thisMonth);
            long opening = cash;
            // 이번 달 남은 수입 = 예상 월수입 - 이번 달 이미 들어온 "정기" 수입(일회성 지원금은 예상에 안 들어 있으므로 뺄 것도 없다)
            long income = current ? Math.max(0, expectedIncome - soFar.recurringIncome()) : expectedIncome;
            long spend = current ? Math.max(0, predictedSpend - soFar.spend()) : predictedSpend;
            long eventCost = eventCost(events, ym, current ? today : null);
            cash = cash + income - spend - eventCost;
            flows.add(new MonthlyCashFlow(month, opening, income, 0L, spend, eventCost, cash));
            if (monthlySd > 0) {
                long half = Math.round(Math.sqrt(index + 1) * monthlySd);
                bands.add(new BalanceBand(month, cash - half, cash + half));
            }
        }

        return new Projection(flows, pastBalances(availableCash, soFar, completed, totals), bands, expectedIncome, source,
                incomeMin, incomeMax, incomeVolatile);
    }

    /** 오늘 잔액에서 이번 달 지금까지의 순흐름을 빼면 지난달 말 잔액, 거기서 달마다 거꾸로 복원. */
    private static List<PastBalance> pastBalances(long availableCash, Totals soFar, List<YearMonth> completed, Map<YearMonth, Totals> totals) {
        List<PastBalance> past = new ArrayList<>();
        long closing = availableCash - (soFar.income() - soFar.spend());
        for (int i = completed.size() - 1; i >= Math.max(0, completed.size() - LOOKBACK_MONTHS - 1); i--) {
            YearMonth month = completed.get(i);
            past.add(0, new PastBalance(month.toString(), closing));
            Totals t = totals.get(month);
            closing -= (t.income() - t.spend());
        }
        return past;
    }

    private static Map<YearMonth, Totals> monthlyTotals(List<FinanceTransaction> transactions, LocalDate today) {
        Map<YearMonth, long[]> raw = new TreeMap<>(); // [0]=전체 수입, [1]=지출, [2]=정기 수입
        for (FinanceTransaction transaction : transactions) {
            if (transaction.occurredOn().isAfter(today)) {
                continue; // 아직 오지 않은 날짜의 거래는 "실제 기록"으로 보지 않는다
            }
            long[] sums = raw.computeIfAbsent(YearMonth.from(transaction.occurredOn()), key -> new long[3]);
            if (transaction.type() == FinanceTransactionType.expense) {
                sums[1] += transaction.amount();
            } else {
                sums[0] += transaction.amount();
                if (!ONE_OFF_INCOME_CATEGORIES.contains(transaction.category())) {
                    sums[2] += transaction.amount();
                }
            }
        }
        Map<YearMonth, Totals> totals = new TreeMap<>();
        raw.forEach((month, sums) -> totals.put(month, new Totals(sums[0], sums[2], sums[1])));
        return totals;
    }

    private static long eventCost(List<JobEvent> events, YearMonth month, LocalDate notBefore) {
        return events.stream()
                .filter(event -> YearMonth.from(event.eventDate()).equals(month))
                .filter(event -> notBefore == null || !event.eventDate().isBefore(notBefore))
                .mapToLong(JobEvent::expectedCost)
                .sum();
    }

    private static double sampleSd(double[] values) {
        if (values.length < 2) {
            return 0;
        }
        double mean = 0;
        for (double value : values) {
            mean += value;
        }
        mean /= values.length;
        double squares = 0;
        for (double value : values) {
            squares += (value - mean) * (value - mean);
        }
        return Math.sqrt(squares / (values.length - 1));
    }

    private static List<String> monthRange(YearMonth start, String end) {
        YearMonth target = YearMonth.parse(end);
        List<String> months = new ArrayList<>();
        for (YearMonth cursor = start; !cursor.isAfter(target); cursor = cursor.plusMonths(1)) {
            months.add(cursor.toString());
        }
        return months;
    }
}
