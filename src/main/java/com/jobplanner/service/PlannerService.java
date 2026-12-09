package com.jobplanner.service;

import com.jobplanner.model.*;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@Service
public class PlannerService {
    private static final Map<String, String> EVENT_TYPE_LABELS = Map.ofEntries(
            Map.entry("document_deadline", "서류 마감"),
            Map.entry("coding_test", "코딩테스트"),
            Map.entry("aptitude_test", "인적성"),
            Map.entry("interview", "면접"),
            Map.entry("language_test", "어학시험"),
            Map.entry("certificate", "자격증"),
            Map.entry("education", "교육"),
            Map.entry("lecture", "강의"),
            Map.entry("other", "기타")
    );

    private final PlannerStore store;
    private final AiClient aiClient;
    private final YouthPolicyClient policyClient;

    public PlannerService(PlannerStore store, AiClient aiClient, YouthPolicyClient policyClient) {
        this.store = store;
        this.aiClient = aiClient;
        this.policyClient = policyClient;
    }

    public PlanAnalysis buildPlan(UserProfile profile) {
        List<FinanceTransaction> transactions = store.listTransactions(profile.userId());
        List<FinancialRecord> records = monthlyRecordsFromTransactions(profile.userId(), transactions);
        SpendPrediction spendPrediction = withHighlights(predictSpend(profile.userId(), records), transactions);
        long predictedSpend = spendPrediction.predictedSpend();
        long recentAverage = spendPrediction.recentAverage();
        // 월수입은 프로필 설정값이 아니라 가계부 최근 평균을 우선한다(기록이 모자랄 때만 설정값으로 보충).
        // 계산 규칙은 CashFlowProjector 참고.
        CashFlowProjector.Projection projection = CashFlowProjector.project(
                today(), profile.availableCash(), profile.monthlyIncome(), transactions,
                store.listEvents(profile.userId()), predictedSpend, profile.targetJobMonth());
        List<MonthlyCashFlow> flows = projection.flows();
        List<String> months = flows.stream().map(MonthlyCashFlow::month).toList();
        String shortageMonth = flows.stream().filter(flow -> flow.closingCash() < 0).map(MonthlyCashFlow::month).findFirst().orElse(null);

        long targetBalance = flows.isEmpty() ? profile.availableCash() : flows.getLast().closingCash();
        long spendDelta = predictedSpend - recentAverage;
        double deltaRate = recentAverage == 0 ? 0 : Math.round((spendDelta * 1000.0 / recentAverage)) / 10.0;
        long fixedFutureCost = flows.stream().mapToLong(MonthlyCashFlow::jobEventCost).sum();
        int monthCount = Math.max(1, months.size());
        long recommendedLimit = Math.max(0, (profile.availableCash() + projection.expectedMonthlyIncome() * monthCount - fixedFutureCost) / monthCount);
        String status = targetBalance >= 500_000 ? "stable" : targetBalance >= 0 ? "caution" : "risk";
        Double monthsUntilShortage = shortageMonth == null ? (double) months.size() : (double) months.indexOf(shortageMonth) + 1;

        JobEvent nextEvent = findNextEvent(profile.userId());
        GuideOutcome guideOutcome = guide(profile.userId(), status, targetBalance, shortageMonth, recommendedLimit, nextEvent);
        return new PlanAnalysis(
                predictedSpend,
                recentAverage,
                spendDelta,
                deltaRate,
                monthsUntilShortage,
                shortageMonth,
                targetBalance,
                Math.max(0, -targetBalance),
                recommendedLimit,
                status,
                flows,
                guideOutcome.text(),
                guideOutcome.personalized(),
                guideOutcome.contextCount(),
                spendPrediction.impacts(),
                spendPrediction.personalBaseline(),
                spendPrediction.comparison(),
                spendPrediction.currentMonthEstimated(),
                projection.expectedMonthlyIncome(),
                projection.incomeSource(),
                projection.pastBalances(),
                projection.bands(),
                projection.recentIncomeMin(),
                projection.recentIncomeMax(),
                projection.incomeVolatile(),
                bigSpends(transactions)
        );
    }

    // 대시보드의 소비 예측/피드백 기능을 가계부 캘린더로 옮기면서, AI 예측 입력값도
    // 별도로 수기 입력하던 월별 금융 기록 대신 가계부에 실제로 기록된 거래 내역을
    // 월별로 집계해서 사용한다. 카드 청구/한도 관련 필드(bill/balance/creditScore)는
    // 가계부에 없는 개념이라 0/null로 채우고, AI 서비스 쪽에서 결측으로 처리한다.
    private List<FinancialRecord> monthlyRecordsFromTransactions(String userId, List<FinanceTransaction> transactions) {
        // 인덱스: 0=총지출, 1=총수입, 2=식비, 3=교통, 4=주거+통신(납부), 5=쇼핑, 6=여가
        Map<String, long[]> totalsByMonth = new TreeMap<>();
        LocalDate today = today();
        for (FinanceTransaction transaction : transactions) {
            if (transaction.occurredOn().isAfter(today)) {
                continue; // 아직 오지 않은 날짜의 거래는 실제 기록이 아니므로 예측 입력에서 뺀다
            }
            String month = YearMonth.from(transaction.occurredOn()).toString();
            long[] totals = totalsByMonth.computeIfAbsent(month, key -> new long[7]);
            if (transaction.type() == FinanceTransactionType.expense) {
                totals[0] += transaction.amount();
                int categoryIndex = categoryIndex(transaction.category());
                if (categoryIndex >= 0) {
                    totals[categoryIndex] += transaction.amount();
                }
            } else {
                totals[1] += transaction.amount();
            }
        }
        List<FinancialRecord> records = new ArrayList<>();
        for (Map.Entry<String, long[]> entry : totalsByMonth.entrySet()) {
            long[] totals = entry.getValue();
            records.add(new FinancialRecord(
                    userId, entry.getKey(), totals[0], 0, 0, null, totals[1],
                    totals[2], totals[3], totals[4], totals[5], totals[6]
            ));
        }
        return records;
    }

    // 가계부 카테고리 -> AI 학습데이터(AI Hub 카드데이터)의 업종별 이용금액 컬럼 매핑.
    // housing·communication은 둘 다 "정기 납부성" 고정비라 원본의 "이용금액_납부"(payment_spend)
    // 하나로 합친다. "기타"는 대응되는 학습 컬럼이 없어 -1(카테고리 버킷에 안 더함) - 억지로
    // 맞추면 그 피처의 의미가 왜곡된다. 총지출(totals[0])에는 카테고리와 상관없이 항상 더해진다.
    private static int categoryIndex(String category) {
        return switch (category) {
            case "food" -> 2;
            case "transport" -> 3;
            case "housing", "communication" -> 4;
            case "shopping" -> 5;
            case "leisure" -> 6;
            default -> -1;
        };
    }

    public List<MatchedPolicy> matchPolicies(UserProfile profile) {
        return policyClient.fetchAllPolicies(new PolicySearchRequest(1, 100, null, null, "일자리", "취업", null, null)).stream()
                .map(policy -> matchPolicy(policy, profile))
                .sorted(Comparator.comparing(MatchedPolicy::matchScore).reversed())
                .toList();
    }

    public List<Policy> searchPolicies(PolicySearchRequest request) {
        return policyClient.fetchPolicies(request);
    }

    private MatchedPolicy matchPolicy(Policy policy, UserProfile profile) {
        int score = 0;
        List<String> matched = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        if (policy.ageLimited() && policy.minAge() <= profile.age() && profile.age() <= policy.maxAge()) {
            score += 30;
            matched.add("연령 조건 일치");
        } else if (!policy.ageLimited()) {
            missing.add("연령 조건 공고 확인 필요");
        } else {
            missing.add("연령 조건 불일치");
        }
        if ("전국".equals(policy.region()) || policy.regionCodes().contains(profile.region())) {
            score += 25;
            matched.add("지역 조건 일치");
        } else {
            missing.add("지역 조건 확인 필요");
        }
        if (policy.employmentCode().isBlank()) {
            missing.add("취업상태 조건 공고 확인 필요");
        } else if (policy.employmentStatus() == EmploymentStatus.any || policy.employmentStatus() == profile.employmentStatus()) {
            score += 25;
            matched.add("취업상태 조건 일치");
        } else {
            missing.add("취업상태 조건 불일치");
        }
        if (policy.incomeTypeCode().isBlank()) {
            missing.add("소득 조건 공고 확인 필요");
        } else if (policy.incomeLimit() == null || profile.monthlyIncomeForPolicy() <= policy.incomeLimit()) {
            score += 20;
            matched.add("소득 조건 일치");
        } else {
            missing.add("소득 조건 초과");
        }
        return MatchedPolicy.from(policy, score, matched, missing);
    }

    private JobEvent findNextEvent(String userId) {
        LocalDate today = today();
        return store.listEvents(userId).stream()
                .filter(event -> !event.eventDate().isBefore(today))
                .min(Comparator.comparing(JobEvent::eventDate))
                .orElse(null);
    }

    // 서버(컨테이너)는 UTC라 한국 날짜와 하루 가까이 어긋날 수 있어서 한국 기준으로 오늘을 정한다.
    private static LocalDate today() {
        return LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
    }

    private String currentMonth() {
        return YearMonth.from(today()).toString();
    }

    private long number(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }

    private SpendPrediction predictSpend(String userId, List<FinancialRecord> records) {
        // A brand-new user has no ledger entries yet, so there's nothing to predict
        // from - skip the AI call entirely rather than sending it an empty history.
        if (records.isEmpty()) {
            return new SpendPrediction(0L, 0L, List.of(), null, List.of(), false);
        }
        try {
            Map<String, Object> response = aiClient.predictSpending(userId, records);
            return new SpendPrediction(
                    number(response.get("predicted_next_spend")),
                    number(response.get("recent_average_spend")),
                    parseImpacts(response.get("feature_importance")),
                    response.get("personal_baseline_spend") == null ? null : number(response.get("personal_baseline_spend")),
                    parseComparison(response.get("category_comparison")),
                    Boolean.TRUE.equals(response.get("current_month_estimated"))
            );
        } catch (RuntimeException ignored) {
            // The cash-flow calculation remains useful even if the prediction
            // service is unavailable or errors out; same fallback strategy as guide().
            return new SpendPrediction(0L, 0L, List.of(), null, List.of(), false);
        }
    }

    // AI 서버 응답은 Map으로 느슨하게 받으므로(AiClient.predictSpending 참고), feature_importance
    // 배열도 List<Map<String,Object>>로 들어온다. 형태가 예상과 다르면(구버전 응답 등) 조용히
    // 빈 리스트로 - 설명 문구 하나 때문에 잔액 계산 전체가 죽으면 안 된다.
    @SuppressWarnings("unchecked")
    private List<SpendingImpact> parseImpacts(Object rawImpacts) {
        if (!(rawImpacts instanceof List<?> list)) {
            return List.of();
        }
        List<SpendingImpact> impacts = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                impacts.add(new SpendingImpact(
                        String.valueOf(map.get("feature")),
                        String.valueOf(map.get("description")),
                        number(map.get("impact_won")),
                        String.valueOf(map.get("direction"))
                ));
            }
        }
        return impacts;
    }

    private List<CategoryComparison> parseComparison(Object rawComparison) {
        if (!(rawComparison instanceof List<?> list)) {
            return List.of();
        }
        List<CategoryComparison> rows = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                rows.add(new CategoryComparison(
                        String.valueOf(map.get("category")),
                        String.valueOf(map.get("label")),
                        number(map.get("average_won")),
                        number(map.get("current_won")),
                        String.valueOf(map.get("status")),
                        List.of()
                ));
            }
        }
        return rows;
    }

    // 항목별 비교의 "이번 달" 숫자가 무엇 때문인지 보이도록, 이번 달(가장 최근 기록 월, 오늘까지) 큰 지출
    // 거래(3만원 이상) 상위 3건을 카테고리별로 붙인다. 메모가 없으면 카테고리 이름으로 대신한다.
    private SpendPrediction withHighlights(SpendPrediction prediction, List<FinanceTransaction> transactions) {
        if (prediction.comparison().isEmpty() || transactions.isEmpty()) {
            return prediction;
        }
        LocalDate today = today();
        YearMonth latest = latestRecordedMonth(transactions, today);
        if (latest == null) {
            return prediction;
        }
        Map<String, List<SpendHighlight>> byCategory = new HashMap<>();
        transactions.stream()
                .filter(t -> t.type() == FinanceTransactionType.expense && t.amount() >= 30_000)
                .filter(t -> YearMonth.from(t.occurredOn()).equals(latest) && !t.occurredOn().isAfter(today))
                .sorted(Comparator.comparingLong(FinanceTransaction::amount).reversed())
                .forEach(t -> {
                    List<SpendHighlight> list = byCategory.computeIfAbsent(comparisonKey(t.category()), k -> new ArrayList<>());
                    if (list.size() < 3) {
                        String label = t.memo() == null || t.memo().isBlank() ? categoryLabel(t.category()) : t.memo().trim();
                        list.add(new SpendHighlight(t.occurredOn().getMonthValue() + "/" + t.occurredOn().getDayOfMonth(), label, t.amount()));
                    }
                });
        List<CategoryComparison> enriched = prediction.comparison().stream()
                .map(row -> new CategoryComparison(row.category(), row.label(), row.averageWon(), row.currentWon(), row.status(),
                        byCategory.getOrDefault(row.category(), List.of())))
                .toList();
        return new SpendPrediction(prediction.predictedSpend(), prediction.recentAverage(), prediction.impacts(),
                prediction.personalBaseline(), enriched, prediction.currentMonthEstimated());
    }

    private static YearMonth latestRecordedMonth(List<FinanceTransaction> transactions, LocalDate today) {
        return transactions.stream()
                .filter(t -> !t.occurredOn().isAfter(today))
                .map(t -> YearMonth.from(t.occurredOn()))
                .max(Comparator.naturalOrder()).orElse(null);
    }

    // "이번 달 큰 지출": 월세·통신비 같은 매달 나가는 고정비는 뺀, 이번 달(오늘까지) 3만원 이상 지출 상위 4건.
    // 항목별 ▲▼ 설명과 달리 늘었는지 줄었는지와 상관없이 "무엇에 돈을 썼는지"를 보여주기 위한 목록이다.
    private List<SpendHighlight> bigSpends(List<FinanceTransaction> transactions) {
        LocalDate today = today();
        YearMonth latest = latestRecordedMonth(transactions, today);
        if (latest == null) {
            return List.of();
        }
        return transactions.stream()
                .filter(t -> t.type() == FinanceTransactionType.expense && t.amount() >= 30_000)
                .filter(t -> YearMonth.from(t.occurredOn()).equals(latest) && !t.occurredOn().isAfter(today))
                .filter(t -> !"housing".equals(t.category()) && !"communication".equals(t.category()))
                .sorted(Comparator.comparingLong(FinanceTransaction::amount).reversed())
                .limit(4)
                .map(t -> new SpendHighlight(
                        t.occurredOn().getMonthValue() + "/" + t.occurredOn().getDayOfMonth(),
                        t.memo() == null || t.memo().isBlank() ? categoryLabel(t.category()) : t.memo().trim(),
                        t.amount()))
                .toList();
    }

    // AI 쪽 항목 키(payment/dining/...)와 가계부 카테고리의 대응 - predictor.py의 _COMPARISON_ROWS와 맞춰야 한다.
    private static String comparisonKey(String category) {
        return switch (category) {
            case "housing", "communication" -> "payment";
            case "food" -> "dining";
            case "transport" -> "transport";
            case "shopping" -> "shopping";
            case "leisure" -> "leisure";
            default -> "other";
        };
    }

    private static String categoryLabel(String category) {
        return switch (category) {
            case "housing" -> "주거";
            case "communication" -> "통신";
            case "food" -> "식비";
            case "transport" -> "교통";
            case "shopping" -> "쇼핑";
            case "leisure" -> "여가";
            default -> "기타";
        };
    }

    private record SpendPrediction(long predictedSpend, long recentAverage, List<SpendingImpact> impacts, Long personalBaseline,
                                   List<CategoryComparison> comparison, boolean currentMonthEstimated) {
    }

    private GuideOutcome guide(String userId, String status, long targetBalance, String shortageMonth, long recommendedLimit, JobEvent nextEvent) {
        try {
            Map<String, Object> response = aiClient.buildFinancialGuide(userId, status, targetBalance, shortageMonth, recommendedLimit, nextEvent);
            Object guide = response.get("guide");
            if (guide != null && !String.valueOf(guide).isBlank()) {
                boolean personalized = Boolean.TRUE.equals(response.get("personalized"));
                int contextCount = (int) number(response.getOrDefault("context_count", 0));
                return new GuideOutcome(String.valueOf(guide), personalized, contextCount);
            }
        } catch (RuntimeException ignored) {
            // The cash-flow calculation remains useful if the optional RAG
            // service is unavailable; use the same deterministic fallback.
        }
        String fallback;
        if ("risk".equals(status)) {
            fallback = shortageMonth + "에 자금 부족이 예상됩니다. 월 지출을 " + String.format("%,d", recommendedLimit) + "원 이하로 낮추고 정책 지원을 우선 확인하세요.";
        } else if ("caution".equals(status)) {
            fallback = "목표 취업월까지 여유가 크지 않습니다. 다음 달 예상지출 변화와 면접·시험 비용을 같이 관리하세요.";
        } else {
            fallback = "목표 취업월까지 현금흐름은 안정권입니다. 취업 일정 비용을 캘린더에서 계속 관리하세요.";
        }
        if (nextEvent != null) {
            String label = EVENT_TYPE_LABELS.getOrDefault(nextEvent.eventType().name(), nextEvent.eventType().name());
            fallback += " 가장 가까운 일정은 " + nextEvent.eventDate() + "의 " + nextEvent.title() + "(" + label + ")이니 이것부터 준비하세요.";
        }
        return new GuideOutcome(fallback, false, 0);
    }

    private record GuideOutcome(String text, boolean personalized, int contextCount) {
    }
}
