package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.entity.StockFiling.Level;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** How serious an SEC filing is and what to call it, from its form and item codes only. */
public final class FilingRules {

	public record Rule(Level level, String title) {
	}

	private static final Map<String, Rule> ITEMS = new LinkedHashMap<>();

	static {
		// Most serious first: the title follows this order.
		ITEMS.put("4.02", new Rule(Level.URGENT, "과거 재무제표를 믿을 수 없다고 공시"));
		ITEMS.put("1.03", new Rule(Level.URGENT, "파산 또는 법정관리"));
		ITEMS.put("3.01", new Rule(Level.URGENT, "상장폐지·상장 기준 미달 통보 또는 거래소 이전"));
		ITEMS.put("2.02", new Rule(Level.IMPORTANT, "실적 관련 발표"));
		ITEMS.put("4.01", new Rule(Level.IMPORTANT, "회계법인 교체"));
		ITEMS.put("2.06", new Rule(Level.IMPORTANT, "큰 자산 손실 처리"));
		ITEMS.put("2.04", new Rule(Level.IMPORTANT, "빚을 앞당겨 갚아야 하는 사건"));
		ITEMS.put("1.05", new Rule(Level.IMPORTANT, "사이버 보안 사고"));
		ITEMS.put("5.01", new Rule(Level.IMPORTANT, "경영권 변경"));
		ITEMS.put("2.01", new Rule(Level.IMPORTANT, "회사·자산 인수 또는 매각 완료"));
		ITEMS.put("1.01", new Rule(Level.IMPORTANT, "큰 계약 체결"));
		ITEMS.put("1.02", new Rule(Level.IMPORTANT, "큰 계약 종료"));
		ITEMS.put("2.03", new Rule(Level.IMPORTANT, "새로운 큰 빚"));
		ITEMS.put("2.05", new Rule(Level.IMPORTANT, "구조조정 비용"));
		ITEMS.put("5.02", new Rule(Level.IMPORTANT, "임원·이사 변경"));
		// Investigations, lawsuits and buybacks usually come under this one.
		ITEMS.put("8.01", new Rule(Level.IMPORTANT, "회사가 알리는 주요 사건"));
		ITEMS.put("3.02", new Rule(Level.REFERENCE, "주식 비공개 발행"));
		ITEMS.put("3.03", new Rule(Level.REFERENCE, "주주 권리 변경"));
		ITEMS.put("5.03", new Rule(Level.REFERENCE, "정관 변경"));
		ITEMS.put("5.07", new Rule(Level.REFERENCE, "주주총회 투표 결과"));
		ITEMS.put("7.01", new Rule(Level.REFERENCE, "투자자 설명 자료"));
	}

	private static final Map<String, Rule> FORMS = Map.ofEntries(
			Map.entry("10-Q", new Rule(Level.IMPORTANT, "분기 보고서")),
			Map.entry("10-K", new Rule(Level.IMPORTANT, "연간 보고서")),
			Map.entry("20-F", new Rule(Level.IMPORTANT, "연간 보고서")),
			Map.entry("40-F", new Rule(Level.IMPORTANT, "연간 보고서")),
			Map.entry("10-Q/A", new Rule(Level.IMPORTANT, "분기 보고서 수정")),
			Map.entry("10-K/A", new Rule(Level.IMPORTANT, "연간 보고서 수정")),
			Map.entry("20-F/A", new Rule(Level.IMPORTANT, "연간 보고서 수정")),
			Map.entry("NT 10-Q", new Rule(Level.IMPORTANT, "분기 보고서 제출 지연 통보")),
			Map.entry("NT 10-K", new Rule(Level.IMPORTANT, "연간 보고서 제출 지연 통보")),
			Map.entry("25", new Rule(Level.IMPORTANT, "상장폐지 신청 (채권만일 수도 있음)")),
			Map.entry("25-NSE", new Rule(Level.IMPORTANT, "거래소의 상장폐지 신청 (채권만일 수도 있음)")),
			Map.entry("6-K", new Rule(Level.REFERENCE, "해외 기업 수시 공시")),
			Map.entry("3", new Rule(Level.REFERENCE, "내부자 보유 신고")),
			Map.entry("4", new Rule(Level.REFERENCE, "내부자 매매 신고")),
			Map.entry("144", new Rule(Level.REFERENCE, "내부자 매도 예정 신고")),
			Map.entry("DEF 14A", new Rule(Level.REFERENCE, "주주총회 안내서")));

	private FilingRules() {
	}

	public static Rule classify(String form, String items) {
		if (form.startsWith("8-K")) {
			List<Rule> found = new ArrayList<>();
			ITEMS.forEach((code, rule) -> {
				if (items != null && items.contains(code)) {
					found.add(rule);
				}
			});
			if (found.isEmpty()) {
				return new Rule(Level.REFERENCE, "수시 공시");
			}
			Level level = found.stream().map(Rule::level).min(Enum::compareTo).orElseThrow();
			// An amendment is worth knowing about, but it repeats news that was already announced.
			return new Rule(level, found.stream().filter(rule -> rule.level() == level).map(Rule::title).limit(3)
					.collect(Collectors.joining(", ")) + (form.endsWith("/A") ? " (수정)" : ""));
		}
		return FORMS.getOrDefault(form, new Rule(Level.REFERENCE, form + " 서류"));
	}
}
