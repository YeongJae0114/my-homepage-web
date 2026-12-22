package com.myhome.backend.domain.alex;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.myhome.backend.domain.alex.AlexBriefingService.BriefingResponse;
import com.myhome.backend.domain.alex.AlexBriefingService.Part;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient;
import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.KisClient.KisDailyPrice;
import com.myhome.backend.domain.portfolio.client.KisClient.KisQuote;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient.NewsHeadline;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.DashboardResponse;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.service.DashboardService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import tools.jackson.databind.json.JsonMapper;

class AlexBriefingServiceTest {

	private static final String ANSWER = """
			{"marketReason":"반도체 기대가 커졌기 때문입니다.","stockReason":"목표가가 999달러로 올랐습니다.",
			 "news":{"id":"n0","title":"새 칩 주문 증가","body":"주문이 12% 늘었습니다.","caption":"새 칩 주문이 늘었습니다",
			 "speech":"새 칩 주문이 12% 늘었습니다."}}""";

	private final KisClient kis = mock(KisClient.class);
	private final MarketNewsRssClient news = mock(MarketNewsRssClient.class);
	private final GeminiReportClient gemini = mock(GeminiReportClient.class);
	private final DashboardService dashboard = mock(DashboardService.class);
	private final InstrumentRepository instruments = mock(InstrumentRepository.class);
	private final Clock clock = mock(Clock.class);
	private AlexBriefingService service;

	@BeforeEach
	void setUp() {
		DriverManagerDataSource dataSource = new DriverManagerDataSource(
				"jdbc:h2:mem:alex_" + System.nanoTime() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		new ResourceDatabasePopulator(new ClassPathResource("db/migration/V22__create_alex_briefings.sql")).execute(dataSource);
		service = new AlexBriefingService(kis, news, gemini, dashboard, instruments, JdbcClient.create(dataSource),
				JsonMapper.builder().build(), clock);

		when(kis.isConfigured()).thenReturn(true);
		when(kis.fetchOverseasIndex("SPX")).thenReturn(quote("6892.10", "0.31"));
		when(kis.fetchOverseasIndex("COMP")).thenReturn(quote("23840.12", "0.42"));
		when(kis.fetchOverseasIndex(".DJI")).thenThrow(new IllegalStateException("down"));
		when(kis.fetchWonPerDollar()).thenReturn(quote("1452.30", "-0.30"));
		DashboardResponse empty = mock(DashboardResponse.class);
		when(empty.holdings()).thenReturn(List.of());
		when(dashboard.getDashboard("1M")).thenReturn(empty);
		Instrument nvidia = stock(1L, "NVDA", "엔비디아", Market.NASDAQ, "USD");
		Instrument hyundai = stock(2L, "005380", "현대차", Market.KRX, "KRW");
		when(instruments.findByWatchedTrueAndActiveTrueOrderByMarketAscNameAsc()).thenReturn(List.of(hyundai, nvidia));
		when(kis.fetchOverseasQuote(Market.NASDAQ, "NVDA")).thenReturn(quote("184.20", "-3.24"));
		when(kis.fetchDomesticQuote("005380")).thenReturn(quote("271500", "1.10"));
		when(kis.fetchOverseasDailyPrices(eq(Market.NASDAQ), eq("NVDA"), any(), any())).thenReturn(List.of(
				new KisDailyPrice(LocalDate.of(2026, 12, 21), new BigDecimal("190.40")),
				new KisDailyPrice(LocalDate.of(2026, 12, 22), new BigDecimal("184.20"),
						new BigDecimal("189.00"), new BigDecimal("191.00"), new BigDecimal("183.10"))));
		when(news.fetchUsMarketHeadlines(any())).thenReturn(List.of(
				new NewsHeadline("월스트리트저널(시장)", "Chip orders rise 12%", "Demand is strong.", Instant.parse("2026-12-22T19:00:00Z"))));
		when(news.fetchKrMarketHeadlines(any())).thenReturn(List.of(new NewsHeadline("한경 증권", "코스피 새 기록", "", null)));
		when(gemini.canWriteForAlex()).thenReturn(true);
		when(gemini.writeForAlex(anyString(), anyString(), eq(false))).thenReturn(ANSWER);
	}

	@Test
	void saysRealNumbersAndDropsTheOnesTheAiMadeUp() {
		at("2026-12-23T06:15");
		service.prepare();
		BriefingResponse briefing = service.today();
		verify(gemini, times(1)).writeForAlex(anyString(), anyString(), eq(false));

		assertThat(briefing.date()).isEqualTo(LocalDate.of(2026, 12, 23));
		assertThat(briefing.parts()).extracting(Part::step).containsExactly(0, 1, 2, 3, 4);
		Part market = briefing.parts().get(1);
		assertThat(market.speech()).isEqualTo("간밤 미국 증시는 올랐습니다. S&P 500 0.3% 상승, 나스닥 0.4% 상승했습니다."
				+ " 반도체 기대가 커졌기 때문입니다. 원달러 환율은 1,452원입니다.");
		assertThat(market.focus().basis()).isEqualTo("미국 장 마감 · 12월 22일 기준");
		assertThat(market.focus().quotes().get(2).price()).isNull();

		Part stock = briefing.parts().get(2);
		assertThat(stock.caption()).isEqualTo("엔비디아\n3.2% 하락했습니다");
		// "999" is in no price and no headline.
		assertThat(stock.speech()).isEqualTo("내 종목 중에서는 엔비디아 3.2% 하락, 현대차 1.1% 상승했습니다.");
		assertThat(stock.focus().candles()).singleElement()
				.satisfies(candle -> assertThat(candle.date()).isEqualTo(LocalDate.of(2026, 12, 22)));

		assertThat(briefing.parts().get(3).speech()).isEqualTo("새 칩 주문이 12% 늘었습니다.");
		assertThat(briefing.parts().get(4).speech()).startsWith("오늘 한국 증시는 열립니다");
	}

	@Test
	void goesOnWithoutTheAiAndTriesAgainOnlyInTheMorningRun() {
		when(gemini.writeForAlex(anyString(), anyString(), eq(false))).thenThrow(new IllegalStateException("down")).thenReturn(ANSWER);
		at("2026-12-23T06:15");
		service.prepare();
		Part news = service.today().parts().get(3);
		assertThat(news.focus().title()).isEqualTo("코스피 새 기록");
		assertThat(news.speech()).isEqualTo("오늘의 소식입니다. 코스피 새 기록");
		verify(gemini, times(1)).writeForAlex(anyString(), anyString(), eq(false));

		at("2026-12-23T06:20");
		service.prepare();
		assertThat(service.today().parts().get(3).focus().title()).isEqualTo("새 칩 주문 증가");
		at("2026-12-23T06:25");
		service.prepare();
		verify(gemini, times(2)).writeForAlex(anyString(), anyString(), eq(false));
	}

	@Test
	void aBriefingMadeInTheNightIsMadeAgainOnceNewYorkHasClosed() {
		at("2026-12-23T05:30");
		assertThat(service.today().parts().get(1).focus().basis()).isEqualTo("미국 장 마감 전 · 오늘 05:30 기준");
		assertThat(service.today().parts().get(1).speech()).contains("오르고 있습니다", "상승하고 있습니다");
		at("2026-12-23T06:15");
		service.prepare();
		assertThat(service.today().parts().get(1).focus().basis()).isEqualTo("미국 장 마감 · 12월 22일 기준");
	}

	@Test
	void onASundayThereIsOnlyNews() {
		at("2026-12-27T07:00");
		assertThat(service.today().parts()).extracting(Part::step).containsExactly(0, 3, 4);
		assertThat(service.today().parts().get(2).speech()).startsWith("오늘 한국 증시는 쉽니다");
		verify(kis, never()).fetchOverseasIndex(anyString());
	}

	private void at(String seoul) {
		when(clock.instant()).thenReturn(OffsetDateTime.parse(seoul + ":00+09:00").toInstant());
	}

	private static KisQuote quote(String price, String change) {
		return new KisQuote(new BigDecimal(price), new BigDecimal(change));
	}

	private static Instrument stock(Long id, String symbol, String name, Market market, String currency) {
		Instrument stock = mock(Instrument.class);
		when(stock.getId()).thenReturn(id);
		when(stock.getSymbol()).thenReturn(symbol);
		when(stock.getName()).thenReturn(name);
		when(stock.getMarket()).thenReturn(market);
		when(stock.getTradingCurrency()).thenReturn(currency);
		when(stock.getPriceSource()).thenReturn(Instrument.PriceSource.KIS);
		return stock;
	}
}
