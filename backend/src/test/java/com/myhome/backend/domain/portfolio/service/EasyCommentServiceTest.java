package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.myhome.backend.domain.portfolio.client.FomcCalendar;
import com.myhome.backend.domain.portfolio.client.FredClient;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient;
import com.myhome.backend.domain.portfolio.client.UsEconomyClient;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.SectionFact;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.Commentary;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.EconomyResponse;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.Indicator;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.Point;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.StockJudgement;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.Valuation;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.service.CandleMetricsCalculator.CandleMetrics;
import com.myhome.backend.domain.portfolio.service.InstrumentInsightService.IndexHistory;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

class EasyCommentServiceTest {

	private final UsEconomyClient agencies = mock(UsEconomyClient.class);
	private final FredClient fred = mock(FredClient.class);
	private final GeminiReportClient gemini = mock(GeminiReportClient.class);
	private final InstrumentInsightService insights = mock(InstrumentInsightService.class);
	private final InstrumentRepository instruments = mock(InstrumentRepository.class);
	private final EasyCommentService service = new EasyCommentService(insights, instruments, agencies, fred, mock(FomcCalendar.class), gemini);

	@Test
	void explainsTheAgenciesFiguresAndNeverFreds() {
		when(agencies.fetch()).thenReturn(List.of(item("기준금리", "4.25"), item("못 읽은 지표", null), item("실업률", "4.0")));
		when(fred.fetch()).thenReturn(new EconomyResponse(List.of(item("VIX", "77.7")), List.of(), null));
		when(gemini.writeForEvents(anyString(), anyString(), eq(false)))
				.thenReturn("{\"summary\":\"금리가 높습니다\",\"comments\":{\"1\":\"높은 편입니다\"}}");

		assertThat(service.economy().indicators()).extracting(Indicator::name).containsExactly("기준금리", "못 읽은 지표", "실업률", "VIX");
		Commentary commentary = service.explainEconomy();
		assertThat(commentary.summary()).isEqualTo("금리가 높습니다");
		assertThat(commentary.comments()).extracting(comment -> comment.label() + "=" + comment.comment())
				.as("a comment the AI left out stays empty").containsExactly("기준금리=높은 편입니다", "실업률=");
		ArgumentCaptor<String> input = ArgumentCaptor.forClass(String.class);
		verify(gemini).writeForEvents(anyString(), input.capture(), eq(false));
		assertThat(input.getValue()).contains("4.25% (직전 4.00%, 1년 전 자료 없음, 2026-12-24 기준)").doesNotContain("77.7", "VIX", "못 읽은 지표", "55.5");

		service.explainEconomy();
		verify(gemini, times(1)).writeForEvents(anyString(), anyString(), eq(false));
		when(agencies.fetch()).thenReturn(List.of(item("기준금리", "4.50")));
		service.explainEconomy();
		verify(gemini, times(2)).writeForEvents(anyString(), anyString(), eq(false));
	}

	@Test
	void saysSoWhenTheAiFails() {
		when(agencies.fetch()).thenReturn(List.of(item("기준금리", "4.25")));
		when(gemini.writeForEvents(anyString(), anyString(), eq(false))).thenThrow(new IllegalStateException("한도"));
		assertThatThrownBy(service::explainEconomy).isInstanceOf(ResponseStatusException.class).hasMessageContaining("AI 분석을 만들지 못했습니다");
	}

	@Test
	void judgesAStockFromItsFiguresAndKeepsOnlyKnownLevels() {
		InstrumentInsightResponse insight = mock(InstrumentInsightResponse.class);
		when(insight.name()).thenReturn("가상테크");
		when(insight.metrics()).thenReturn(mock(CandleMetrics.class));
		when(insight.facts()).thenReturn(List.of(new SectionFact("이익 대비 주가 (PER)", "31.20배")));
		Valuation valuation = mock(Valuation.class);
		when(valuation.per()).thenReturn(new BigDecimal("31.20"));
		when(insight.valuation()).thenReturn(valuation);
		when(agencies.fetch()).thenReturn(List.of(item("국채 10년물 금리", "5.04"), item("실업률", "4.4")));
		when(insight.holdingQuantity()).thenReturn(new BigDecimal("98765"));
		when(insights.getFreshInsight(1L)).thenReturn(insight);
		when(insights.closes(any(), any(), any())).thenReturn(new TreeMap<>());
		when(instruments.findById(1L)).thenReturn(Optional.of(mock(Instrument.class)));
		when(gemini.writeForEvents(anyString(), anyString(), eq(false))).thenReturn("""
				{"summary":"결론","priceLevel":"비싼 편","priceReasons":["하나","","둘","셋","넷"],"riskLevel":"당장 파세요","watch":"PER"}""");

		StockJudgement judgement = service.judgeStock(1L);
		service.judgeStock(1L);

		assertThat(judgement.priceLevel()).isEqualTo("비싼 편");
		assertThat(judgement.priceReasons()).containsExactly("하나", "둘", "셋");
		assertThat(judgement.riskLevel()).as("a word that is not a level").isEqualTo("판단 어려움");
		assertThat(judgement.riskReasons()).isEmpty();
		ArgumentCaptor<String> input = ArgumentCaptor.forClass(String.class);
		verify(gemini, times(1)).writeForEvents(anyString(), input.capture(), eq(false));
		assertThat(input.getValue()).contains("31.20배").doesNotContain("98765");
		assertThat(judgement.facts()).as("the screen shows what the AI was given").containsExactly(new SectionFact("이익 대비 주가 (PER)", "31.20배"),
				new SectionFact("이익수익률 (1 ÷ PER)", "3.21%"),
				new SectionFact("미국 국채 10년물 금리", "5.04% (직전 4.00%, 1년 전 자료 없음, 2026-12-24 기준)"));
		assertThat(EasyCommentService.rateFacts(new BigDecimal("-8"), List.of())).as("a loss has no yield").isEmpty();
	}

	@Test
	void worksOutTheLongRunFiguresAndLeavesOutWhatIsTooShort() {
		LocalDate last = LocalDate.of(2026, 12, 28);
		NavigableMap<LocalDate, BigDecimal> closes = new TreeMap<>(Map.of(
				last.minusYears(5), new BigDecimal("50"), last.minusYears(1), new BigDecimal("100"),
				last.minusDays(200), new BigDecimal("200"), last.minusDays(100), new BigDecimal("120"), last, new BigDecimal("150")));
		IndexHistory index = new IndexHistory("코스피200", new TreeMap<>(Map.of(
				last.minusYears(1), new BigDecimal("100"), last, new BigDecimal("101"))));

		assertThat(EasyCommentService.longRunFacts(closes, index)).containsExactly(
				new SectionFact("장기 가격 위치 (최근 5년, 최저 0, 최고 100)", "67"),
				new SectionFact("장기 등락 (최근 5년)", "+200.0%"),
				new SectionFact("1년 최대 하락폭", "-40.0%"),
				new SectionFact("하루 평균 움직임 (최근 1년)", "55.00% · 코스피200 1.00%"));
		assertThat(EasyCommentService.longRunFacts(closes, null)).last()
				.isEqualTo(new SectionFact("하루 평균 움직임 (최근 1년)", "55.00%"));
		assertThat(EasyCommentService.longRunFacts(new TreeMap<>(closes.tailMap(last.minusDays(200))), index)).isEmpty();
	}

	private static Indicator item(String name, String value) {
		return new Indicator(name, "%", "뜻", false, value == null ? null : new BigDecimal(value), new BigDecimal("4.00"), null,
				LocalDate.parse("2026-12-24"), List.of(new Point(LocalDate.parse("2026-01-02"), new BigDecimal("55.5"))));
	}
}
