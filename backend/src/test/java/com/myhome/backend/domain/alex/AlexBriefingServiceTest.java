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
import com.myhome.backend.domain.alex.AlexBriefingService.Focus;
import com.myhome.backend.domain.alex.AlexBriefingService.Part;
import com.myhome.backend.domain.alex.AlexBriefingService.Row;
import com.myhome.backend.domain.alex.AlexMarketService.QuoteResponse;
import com.myhome.backend.domain.alex.AlexWeatherService.Weather;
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
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import tools.jackson.databind.json.JsonMapper;

class AlexBriefingServiceTest {

	private static final String ANSWER = """
			{"us":"간밤 미국 증시는 분위기가 좋았어요. S&P 500은 0.3%, 나스닥은 0.4% 올랐습니다. 원달러 환율은 1,452원입니다.",
			 "korea":"코스피는 0.8% 올랐지만 코스닥은 0.5% 내렸습니다.",
			 "stocks":"엔비디아가 3.2% 올랐고 현대차도 1.1% 올랐습니다.",
			 "news":[{"id":"n0","title":"새 칩 주문 증가","body":"주문이 12% 늘었습니다.","caption":"새 칩 주문이 늘었습니다","speech":"먼저 새 칩 주문이 12% 늘었습니다."},
			  {"id":"n0","title":"새 칩 주문 증가","body":"","caption":"","speech":"같은 소식입니다."},
			  {"id":"n1","title":"코스피 새 기록","body":"","caption":"기록을 새로 썼습니다","speech":"코스피가 새 기록을 썼습니다."},
			  {"id":"n9","title":"없는 뉴스","body":"","caption":"","speech":"없는 뉴스입니다."}]}""";

	private final KisClient kis = mock(KisClient.class);
	private final MarketNewsRssClient news = mock(MarketNewsRssClient.class);
	private final GeminiReportClient gemini = mock(GeminiReportClient.class);
	private final DashboardService dashboard = mock(DashboardService.class);
	private final InstrumentRepository instruments = mock(InstrumentRepository.class);
	private final AlexWeatherService weather = mock(AlexWeatherService.class);
	private final Clock clock = mock(Clock.class);
	private AlexBriefingService service;

	@BeforeEach
	void setUp() {
		DriverManagerDataSource dataSource = new DriverManagerDataSource(
				"jdbc:h2:mem:alex_" + System.nanoTime() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		new ResourceDatabasePopulator(new ClassPathResource("db/migration/V22__create_alex_briefings.sql")).execute(dataSource);
		service = new AlexBriefingService(kis, news, gemini, dashboard, instruments, JdbcClient.create(dataSource),
				weather, JsonMapper.builder().build(), clock);

		when(kis.isConfigured()).thenReturn(true);
		when(kis.fetchOverseasIndex("SPX")).thenReturn(quote("6892.10", "0.31"));
		when(kis.fetchOverseasIndex("COMP")).thenReturn(quote("23840.12", "0.42"));
		when(kis.fetchOverseasIndex(".DJI")).thenThrow(new IllegalStateException("down"));
		when(kis.fetchDomesticIndex("0001")).thenReturn(quote("3120.55", "0.80"));
		when(kis.fetchDomesticIndex("1001")).thenReturn(quote("912.04", "-0.52"));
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
		assertThat(briefing.parts()).extracting(Part::step).containsExactly(0, 1, 1, 2, 3, 3, 4);
		Part market = briefing.parts().get(1);
		assertThat(market.speech()).startsWith("간밤 미국 증시는 분위기가 좋았어요.");
		assertThat(market.focus().basis()).isEqualTo("미국 장 마감 · 12월 22일 기준");
		assertThat(market.focus().quotes().get(2).price()).isNull();

		Part korea = briefing.parts().get(2);
		assertThat(korea.caption()).isEqualTo("어제 한국장 복기\n엇갈렸습니다");
		assertThat(korea.speech()).isEqualTo("코스피는 0.8% 올랐지만 코스닥은 0.5% 내렸습니다.");
		assertThat(korea.focus().basis()).isEqualTo("어제 한국장 복기 · 12월 22일 마감 기준");

		Part stock = briefing.parts().get(3);
		assertThat(stock.caption()).isEqualTo("엔비디아\n3.2% 하락했습니다");
		// The AI said it had risen.
		assertThat(stock.speech()).isEqualTo("내 종목 중에서는 엔비디아 3.2% 하락, 현대차 1.1% 상승했습니다.");
		assertThat(stock.focus().candles()).singleElement()
				.satisfies(candle -> assertThat(candle.date()).isEqualTo(LocalDate.of(2026, 12, 22)));

		assertThat(briefing.parts().get(4).speech()).isEqualTo("먼저 새 칩 주문이 12% 늘었습니다.");
		assertThat(briefing.parts().get(5).speech()).isEqualTo("코스피가 새 기록을 썼습니다.");
		assertThat(briefing.parts().get(6).speech()).isEqualTo("이상으로 오늘 아침 브리핑을 마치겠습니다. 오늘도 편안하고 좋은 하루 보내세요.");
	}

	@Test
	void goesOnWithoutTheAiAndTriesAgainOnlyInTheMorningRun() {
		when(gemini.writeForAlex(anyString(), anyString(), eq(false))).thenThrow(new IllegalStateException("down")).thenReturn(ANSWER);
		at("2026-12-23T06:15");
		service.prepare();
		assertThat(service.today().parts().get(1).speech()).isEqualTo(
				"간밤 미국 증시는 올랐습니다. S&P 500 0.3% 상승, 나스닥 0.4% 상승했습니다. 원달러 환율은 1,452원입니다.");
		assertThat(service.today().parts().get(2).speech()).isEqualTo("어제 마감한 한국 증시 복기입니다. 어제 한국 증시는 엇갈렸습니다. 코스피 0.8% 상승, 코스닥 0.5% 하락했습니다.");
		Part news = service.today().parts().get(4);
		assertThat(news.focus().title()).isEqualTo("코스피 새 기록");
		assertThat(news.speech()).isEqualTo("오늘의 소식입니다. 코스피 새 기록");
		verify(gemini, times(1)).writeForAlex(anyString(), anyString(), eq(false));

		at("2026-12-23T06:20");
		service.prepare();
		assertThat(service.today().parts().get(4).focus().title()).isEqualTo("새 칩 주문 증가");
		at("2026-12-23T06:25");
		service.prepare();
		verify(gemini, times(2)).writeForAlex(anyString(), anyString(), eq(false));
	}

	@Test
	void aBriefingMadeInTheNightIsMadeAgainOnceNewYorkHasClosed() {
		at("2026-12-23T05:30");
		assertThat(service.today().parts().get(1).focus().basis()).isEqualTo("미국 장 마감 전 · 오늘 05:30 기준");
		assertThat(service.today().parts().get(1).caption()).isEqualTo("간밤 미국 증시는\n오르고 있습니다");
		at("2026-12-23T06:15");
		service.prepare();
		assertThat(service.today().parts().get(1).focus().basis()).isEqualTo("미국 장 마감 · 12월 22일 기준");
	}

	@Test
	void onASundayThereIsNewsAndWeather() {
		Focus table = new Focus("weather", "수원 · 07:00 기준", null, null, null, null, "Open-Meteo · CAMS", null, List.of(new Row("지금", "2°")));
		when(weather.weather()).thenReturn(Optional.of(new Weather(null, "지금 2도", "오늘 날씨입니다.", table, Map.of())));
		at("2026-12-27T07:00");
		assertThat(service.today().parts()).extracting(Part::step).containsExactly(0, 0, 3, 3, 4);
		assertThat(service.today().parts().get(1).focus()).isEqualTo(table);
		assertThat(service.today().parts().get(4).speech()).isEqualTo("이상으로 오늘 아침 브리핑을 마치겠습니다. 오늘도 편안하고 좋은 하루 보내세요.");
		verify(kis, never()).fetchOverseasIndex(anyString());
	}

	@Test
	void fetchesStockSpecificNewsAndSkipsHeadlinesSpokenYesterday() {
		// Day 1 (Dec 22): Alex speaks about "코스피 새 기록"
		when(gemini.canWriteForAlex()).thenReturn(false);
		at("2026-12-22T06:15");
		service.prepare();
		assertThat(service.today().parts()).anyMatch(p -> p.step() == 3 && p.speech().contains("코스피 새 기록"));

		// Day 2 (Dec 23): general feed still has "코스피 새 기록", while stock-specific search returns a brand-new Hyundai headline
		when(news.fetchStockSpecificHeadlines(any(), eq(1), eq(3))).thenReturn(List.of(
				new NewsHeadline("조선비즈", "현대차 북미 로봇 생산 확대", "생산 라인 증설", Instant.parse("2026-12-22T20:00:00Z"))));
		at("2026-12-23T06:15");
		service.prepare();
		BriefingResponse day2 = service.today();
		assertThat(day2.parts().stream().filter(p -> p.step() == 3).map(Part::speech).toList())
				.anyMatch(s -> s.contains("현대차 북미 로봇 생산 확대"))
				.noneMatch(s -> s.contains("코스피 새 기록"));
		verify(news, times(2)).fetchStockSpecificHeadlines(any(), eq(1), eq(3));
	}

	@Test
	void acceptsOnlyWordsThatMatchThePrices() {
		List<QuoteResponse> quotes = List.of(new QuoteResponse("NASDAQ", null, null, new BigDecimal("0.42"), null),
				new QuoteResponse("DOW", null, null, new BigDecimal("-0.18"), null));
		for (String good : List.of("나스닥은 0.4% 오르고 다우는 0.2% 내렸습니다.", "다우는 0.2퍼센트 하락했지만, 나스닥은 0.4퍼센트 상승했습니다.")) {
			assertThat(AlexBriefingService.saysTheMoves(good, quotes, "")).as(good).isTrue();
		}
		for (String bad : List.of("나스닥은 0.2% 오르고 다우는 0.4% 내렸습니다.", "나스닥은 0.4%, 다우는 0.2% 올랐습니다.", "나스닥은 0.4% 올랐습니다.",
				"나스닥은 0.4% 오르고 다우는 0.2% 내려 3주 만에 가장 낮았습니다.", "나스닥은 0.4%입니다. 다우는 0.2% 내렸습니다.")) {
			assertThat(AlexBriefingService.saysTheMoves(bad, quotes, "")).as(bad).isFalse();
		}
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
