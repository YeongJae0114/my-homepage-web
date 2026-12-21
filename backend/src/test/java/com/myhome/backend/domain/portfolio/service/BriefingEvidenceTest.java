package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhome.backend.domain.portfolio.client.GeminiReportClient.DirectionItem;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient.NewsHeadline;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.BriefingDirection;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BriefingEvidenceTest {

	@Test
	void usesOriginalSourceForMatchingTickerAndRejectsLateOrUnrelatedSources() {
		Instant close = Instant.parse("2026-12-18T21:00:00Z");
		var quotes = new LinkedHashMap<String, BriefingEvidence.Quote>();
		quotes.put("NASDAQ/NVDA", new BriefingEvidence.Quote("NVDA", "엔비디아", new BigDecimal("5.20"),
				"KIS", "시장 지수", new BigDecimal("1.10")));
		quotes.put("NASDAQ/MSFT", new BriefingEvidence.Quote("MSFT", "마이크로소프트", new BigDecimal("-3.80"),
				"KIS", "시장 지수", new BigDecimal("-3.20")));
		var evidence = new BriefingEvidence(LocalDate.of(2026, 12, 18), close, quotes, List.of(
				new NewsHeadline("가상 기업 발표", "Nvidia raises revenue guidance", "Forecast raised from 100 to 110.",
						close.minusSeconds(300), "https://example.test/nvda"),
				new NewsHeadline("가상 장후 기사", "Microsoft announces earnings", "Late", close.plusSeconds(1), "https://example.test/late"),
				new NewsHeadline("무관한 기사", "가상 물류 기업의 실적 발표", "", close.minusSeconds(300), "https://example.test/unrelated")));

		var bull = evidence.reasons(BriefingDirection.BULLISH, List.of(
				new DirectionItem("NASDAQ/NVDA", "N1", "전망 100에서 110으로 상향", "기대 매출 개선", "다음 실적"),
				new DirectionItem("NASDAQ/NVDA", "N1", "중복", "중복", null)));
		assertThat(bull).singleElement().satisfies(item -> {
			assertThat(item.changePct()).isEqualByComparingTo("5.20");
			assertThat(item.sources()).singleElement().satisfies(source -> {
				assertThat(source.url()).isEqualTo("https://example.test/nvda");
				assertThat(source.publishedAt().toInstant()).isEqualTo(close.minusSeconds(300));
			});
		});
		assertThat(evidence.promptData().toString()).doesNotContain("https://example.test/late");
		var bear = evidence.reasons(BriefingDirection.BEARISH, List.of(
				new DirectionItem("NASDAQ/MSFT", "N2", "관련 없는 원인", "모델 추측", null)));
		assertThat(bear).singleElement().satisfies(item -> {
			assertThat(item.sources()).isEmpty();
			assertThat(item.event()).isNull();
			assertThat(item.explanation()).contains("같은 방향", "확인되지 않았습니다");
		});
	}

	@Test
	void reportsObservedMovementWithoutInventingAnIndividualCauseOrComparison() {
		var evidence = new BriefingEvidence(LocalDate.of(2026, 12, 18), Instant.parse("2026-12-18T06:30:00Z"),
				Map.of("KRX/001234", new BriefingEvidence.Quote("001234", "가상종목", new BigDecimal("-2.40"),
						"저장 일봉", null, null)), List.of());
		assertThat(evidence.reasons(BriefingDirection.BEARISH, List.of())).singleElement().satisfies(item -> {
			assertThat(item.comparisonPct()).isNull();
			assertThat(item.event()).isNull();
			assertThat(item.explanation()).contains("개별 등락 원인을 찾지 못했습니다");
		});
		assertThat(evidence.reasons(BriefingDirection.BULLISH, List.of())).isEmpty();
		assertThat(BriefingEvidence.articleUrl("javascript:alert(1)")).isNull();
	}
}
