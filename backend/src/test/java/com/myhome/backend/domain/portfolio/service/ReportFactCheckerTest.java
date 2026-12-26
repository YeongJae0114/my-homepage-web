package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhome.backend.domain.portfolio.dto.AiReportDtos.HoldingAnalysis;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.MarketSpotlight;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.RiskAlert;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.StructuredReportContent;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReportFactCheckerTest {

	private static final Map<String, Object> INPUT = Map.of(
			"krBenchmarks", List.of(Map.of("symbol", "069500", "label", "코스피200", "dailyChangePct", -1.26)),
			"holdings", List.of(Map.of("symbol", "005930", "name", "삼성전자", "returnRatePct", 12.34)),
			"krTopTraded", List.of(
					Map.of("symbol", "AAA", "name", "가상전자", "sector", "반도체", "dailyChangePct", 3.5),
					Map.of("symbol", "BBB", "name", "가상화학", "sector", "화학", "dailyChangePct", -2.0)),
			"brandNewKrHeadlines", List.of(Map.of("id", "N1", "source", "한경", "title", "가상전자 관세 25% 면제",
					"url", "https://news.test/1", "publishedAt", "2026-12-22T01:00:00Z")));

	@Test
	void keepsSupportedTextAndDropsSentencesWithUnknownOrReversedPercentages() {
		var result = check("코스피200 -1.3% 마감",
				"코스피200이 1.26% 내렸습니다. 삼성전자는 9.9% 올랐습니다. 한도 70%는 여유 있습니다.\n관세 25% 면제 소식입니다.",
				List.of(), List.of(), List.of());

		assertThat(result.headline()).isEqualTo("코스피200 -1.3% 마감");
		assertThat(result.overallSummary())
				.isEqualTo("코스피200이 1.26% 내렸습니다. 한도 70%는 여유 있습니다.\n관세 25% 면제 소식입니다.");
		assertThat(result.removedCount()).isEqualTo(1);
		assertThat(check("코스피200 +1.26% 급등", "차분한 하루였습니다.", List.of(), List.of(), List.of()).headline())
				.isEqualTo("차분한 하루였습니다.");
	}

	@Test
	void alertsNeedEvidenceAndSourcesComeFromTheInput() {
		var result = check("제목", "요약", List.of(
				new RiskAlert("LOW", "BULLISH", "관세 면제", "수출에 도움", List.of("N1"), null),
				new RiskAlert("LOW", "BEARISH", "지수 하락", "약세", List.of("069500"), null),
				new RiskAlert("LOW", "BEARISH", "근거 없음", "추측", List.of("N9"), null)), List.of(), List.of());

		assertThat(result.riskAlerts()).extracting(RiskAlert::title).containsExactly("관세 면제", "지수 하락");
		assertThat(result.riskAlerts().get(0).sources().get(0).url()).isEqualTo("https://news.test/1");
		assertThat(result.riskAlerts().get(1).sources().get(0).title()).isEqualTo("코스피200 하루 -1.26%");
		assertThat(result.removedCount()).isEqualTo(1);
	}

	@Test
	void spotlightsUseRealQuotesAndSayWhenNoReasonIsConfirmed() {
		var result = check("제목", "요약", List.of(), List.of(
				new HoldingAnalysis("005930", "삼전", "양호", "흐름이 좋습니다", ""),
				new HoldingAnalysis("999999", "없는 종목", "주의", "지어낸 종목", "")), List.of(
				new MarketSpotlight("AAA", "가상", "x", "BULLISH", "+30%", "관세 면제", "", List.of("N1"), null),
				new MarketSpotlight("BBB", "가상화학", "x", "BEARISH", "-9%", "실적이 나쁠 것 같음", "", List.of("BBB"), null),
				new MarketSpotlight("ZZZ", "없음", "x", "BULLISH", "+1%", "추측", "", List.of("N1"), null)));

		assertThat(result.holdingAnalyses()).extracting(HoldingAnalysis::name).containsExactly("삼성전자");
		assertThat(result.marketSpotlights()).extracting(MarketSpotlight::changeSummary).containsExactly("하루 +3.50%", "하루 -2.00%");
		assertThat(result.marketSpotlights()).extracting(MarketSpotlight::whyHot).containsExactly("관세 면제", "확인된 이유 없음");
		assertThat(result.removedCount()).isEqualTo(2);
	}

	@Test
	void movesAccountSentencesOutOfTheMarketPart() {
		StructuredReportContent result = ReportFactChecker.check(new StructuredReportContent("제목",
				"반도체가 올랐어요. 내 계좌도 함께 올랐어요. 국내 자산 시장은 조용했어요.", "환율은 내렸어요.", "",
				"호재가 많았어요.\n보유 종목은 조금 쉬었어요.\n금리를 지켜보세요.", List.of(), List.of(), List.of(), List.of(), List.of(),
				null, null, null, null, "오늘은 평소와 비슷했어요."), INPUT, List.of(), List.of());

		assertThat(result.overallSummary()).isEqualTo("반도체가 올랐어요. 국내 자산 시장은 조용했어요.");
		assertThat(result.finalEasySummary()).isEqualTo("호재가 많았어요.\n금리를 지켜보세요.");
		assertThat(result.mySummary()).isEqualTo("오늘은 평소와 비슷했어요.\n내 계좌도 함께 올랐어요.\n보유 종목은 조금 쉬었어요.");
	}

	private static StructuredReportContent check(String headline, String summary, List<RiskAlert> alerts,
			List<HoldingAnalysis> holdings, List<MarketSpotlight> spotlights) {
		return ReportFactChecker.check(new StructuredReportContent(headline, summary, "", "", "", alerts, holdings,
				List.of(), spotlights, List.of()), INPUT, List.of(), List.of());
	}
}
