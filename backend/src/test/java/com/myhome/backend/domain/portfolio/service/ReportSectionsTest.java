package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.client.TossInvestClient.InvestorFlow;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.HoldingAnalysis;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.ReportSection;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.SectionFact;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.SectionItem;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.StructuredReportContent;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.Holding;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportDataSource;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import com.myhome.backend.domain.portfolio.service.AiReportServiceImpl.SnapshotPayload;
import com.myhome.backend.domain.portfolio.service.CandleMetricsCalculator.CandleMetrics;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReportSectionsTest {

	@Test
	void listsEachStockOnceAndLeavesOutFiguresItDoesNotHave() {
		Holding won = holding(1L, "가상전자", "KRW");
		Holding dollar = holding(2L, "가상테크", "USD");
		InstrumentInsightResponse full = insight(new CandleMetrics(new BigDecimal("82000"), new BigDecimal("0.50"),
				new BigDecimal("-1.20"), new BigDecimal("3.00"), new BigDecimal("8.00"), new BigDecimal("80000"),
				new BigDecimal("2.50"), new BigDecimal("90000"), new BigDecimal("70000"), new BigDecimal("-8.89"), new BigDecimal("1.75")));
		when(full.investorFlow()).thenReturn(new InvestorFlow(LocalDate.of(2026, 12, 24), new BigDecimal("12000"), new BigDecimal("-3000"), null));
		InstrumentInsightResponse recent = insight(new CandleMetrics(new BigDecimal("101.5"), new BigDecimal("1.00"),
				null, null, null, null, null, null, null, null, null));

		// The same stock in two accounts is one entry, and a stock without prices is skipped.
		List<ReportSection> sections = ReportSections.build(new ReportSections.Source(
				List.of(won, won, dollar, holding(3L, "시세 없음", "KRW")), Map.of(1L, full, 2L, recent)));

		assertThat(sections).singleElement().satisfies(section -> {
			assertThat(section.title()).isEqualTo("숫자 점검");
			assertThat(section.items()).extracting(SectionItem::name).containsExactly("가상전자", "가상테크");
			assertThat(section.items().get(0).facts()).containsExactly(
					new SectionFact("현재가", "82,000원"),
					new SectionFact("등락", "1일\u00a0+0.50% · 5일\u00a0-1.20% · 20일\u00a0+3.00% · 60일\u00a0+8.00%"),
					new SectionFact("20일 평균 대비", "+2.50%"),
					new SectionFact("60일 가격 범위", "70,000원 ~ 90,000원"),
					new SectionFact("60일 최고가 대비", "-8.89%"),
					new SectionFact("거래량", "20일 평균의 1.75배"),
					new SectionFact("순매수 (2026-12-24)", "외국인\u00a0+12,000 · 기관\u00a0-3,000"));
			assertThat(section.items().get(1).facts()).containsExactly(
					new SectionFact("현재가", "101.50달러"), new SectionFact("등락", "1일\u00a0+1.00%"));
		});
		assertThat(ReportSections.build(new ReportSections.Source(List.of(), Map.of()))).isEmpty();
	}

	@Test
	void aNewSectionBecomesItsOwnDiscordMessage() {
		StructuredReportContent content = new StructuredReportContent("제목", "총평", "", "", "", List.of(),
				List.of(new HoldingAnalysis("AAA", "가상전자", "주의", "설명", "확인할 점")), List.of(), List.of(), List.of(),
				null, 0, List.of(), List.of(new ReportSection("anything-new", "새 주제",
						List.of(new SectionItem("가상전자", List.of(new SectionFact("항목", "값")))))));

		List<DiscordEmbedMessage> messages = BriefingMessages.of(7L, ReportType.WEEKLY, new SnapshotPayload(
				LocalDate.of(2026, 12, 26), ReportDataSource.KIS_ONLY, Map.of(), new BigDecimal("1000000"), null,
				List.of(), List.of(), List.of()), content);

		assertThat(messages).extracting(DiscordEmbedMessage::title).containsExactly("[주간 · 요약] 2026-12-26",
				"[주간 · 호재] 2026-12-26", "[주간 · 악재] 2026-12-26", "[주간 · 내 종목] 2026-12-26", "[주간 · 새 주제] 2026-12-26");
		assertThat(messages.get(0).fields()).singleElement().satisfies(field -> assertThat(field.value()).isEqualTo("₩1,000,000"));
		assertThat(messages.get(3).fields()).singleElement().satisfies(field -> {
			assertThat(field.name()).isEqualTo("가상전자 · 주의");
			assertThat(field.value()).isEqualTo("설명\n포인트: 확인할 점");
		});
		assertThat(messages.get(4).fields()).singleElement().satisfies(field -> assertThat(field.value()).isEqualTo("항목: 값"));
	}

	private static InstrumentInsightResponse insight(CandleMetrics metrics) {
		InstrumentInsightResponse insight = mock(InstrumentInsightResponse.class);
		when(insight.metrics()).thenReturn(metrics);
		return insight;
	}

	private static Holding holding(long id, String name, String currency) {
		Holding holding = mock(Holding.class);
		when(holding.instrumentId()).thenReturn(id);
		when(holding.name()).thenReturn(name);
		when(holding.tradingCurrency()).thenReturn(currency);
		return holding;
	}
}
