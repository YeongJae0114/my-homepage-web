package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.myhome.backend.domain.portfolio.client.FredClient;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient;
import com.myhome.backend.domain.portfolio.client.UsEconomyClient;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.Commentary;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.EconomyResponse;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.Indicator;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

class EasyCommentServiceTest {

	private final UsEconomyClient agencies = mock(UsEconomyClient.class);
	private final FredClient fred = mock(FredClient.class);
	private final GeminiReportClient gemini = mock(GeminiReportClient.class);
	private final EasyCommentService service = new EasyCommentService(mock(InstrumentInsightService.class), agencies, fred, gemini);

	@Test
	void explainsTheAgenciesFiguresAndNeverFreds() {
		when(agencies.fetch()).thenReturn(List.of(item("기준금리", "4.25"), item("못 읽은 지표", null), item("실업률", "4.0")));
		when(fred.fetch()).thenReturn(new EconomyResponse(List.of(item("VIX", "77.7")), List.of()));
		when(gemini.writeForEvents(anyString(), anyString(), eq(false)))
				.thenReturn("{\"summary\":\"금리가 높습니다\",\"comments\":{\"1\":\"높은 편입니다\"}}");

		assertThat(service.economy().indicators()).extracting(Indicator::name).containsExactly("기준금리", "못 읽은 지표", "실업률", "VIX");
		Commentary commentary = service.explainEconomy();
		assertThat(commentary.summary()).isEqualTo("금리가 높습니다");
		assertThat(commentary.comments()).extracting(comment -> comment.label() + "=" + comment.comment())
				.as("a comment the AI left out stays empty").containsExactly("기준금리=높은 편입니다", "실업률=");
		ArgumentCaptor<String> input = ArgumentCaptor.forClass(String.class);
		verify(gemini).writeForEvents(anyString(), input.capture(), eq(false));
		assertThat(input.getValue()).contains("4.25% (직전 4.00%, 1년 전 자료 없음, 2026-12-24 기준)").doesNotContain("77.7", "VIX", "못 읽은 지표");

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
		assertThatThrownBy(service::explainEconomy).isInstanceOf(ResponseStatusException.class).hasMessageContaining("AI 설명을 만들지 못했습니다");
	}

	private static Indicator item(String name, String value) {
		return new Indicator(name, "%", "뜻", false, value == null ? null : new BigDecimal(value), new BigDecimal("4.00"), null,
				LocalDate.parse("2026-12-24"));
	}
}
