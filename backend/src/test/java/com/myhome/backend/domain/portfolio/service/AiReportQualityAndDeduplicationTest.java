package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient.DirectionItem;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient.GeneratedDirection;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.BriefingDirection;
import com.myhome.backend.domain.portfolio.client.IntegrationStatus;
import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.KisClient.KisQuote;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient.NewsHeadline;
import com.myhome.backend.domain.portfolio.client.TossInvestClient;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.AccountSummary;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.DashboardResponse;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.Exposure;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.Freshness;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.Holding;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.Performance;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.Summary;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.MarketRadarResponse;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.RadarQuoteItem;
import com.myhome.backend.domain.portfolio.entity.Account.AccountType;
import com.myhome.backend.domain.portfolio.entity.AiReport;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportDataSource;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportStatus;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.AssetClass;
import com.myhome.backend.domain.portfolio.entity.Instrument.InstrumentType;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.Instrument.Region;
import com.myhome.backend.domain.portfolio.entity.Instrument.TaxType;
import com.myhome.backend.domain.portfolio.entity.MarketDataSource;
import com.myhome.backend.domain.portfolio.repository.AiReportRepository;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.InvestorProfileRepository;
import com.myhome.backend.domain.portfolio.service.AiReportServiceImpl.ClassifiedNews;
import com.myhome.backend.domain.portfolio.service.AiReportServiceImpl.SnapshotPayload;
import com.myhome.backend.domain.portfolio.service.AiReportServiceImpl.TopicSignature;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.AssetGroup;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class AiReportQualityAndDeduplicationTest {

	@Test
	void classifiesBrandNewVsCrossLingualOngoingTopicsAndDropsSameRunDuplicates() {
		List<TopicSignature> prior = new ArrayList<>();
		AiReportServiceImpl.extractPriorTopicSignatures("""
				{
				  "brandNewHeadlines": [
				    {"source":"월스트리트저널(시장)","title":"Fed Holds Interest Rates Steady, Signals Caution","summary":"Central bank pauses rate cuts."}
				  ]
				}""", null, "미국 중앙은행 기준금리 동결", prior);

		Instant now = Instant.parse("2026-12-17T00:00:00Z");
		// Cross-lingual same topic (English WSJ -> Korean Hankyung on Fed rate hold)
		NewsHeadline crossLingualOngoing = new NewsHeadline("한경 글로벌마켓", "미 연준 기준금리 동결 시사…신중론 강조", "파월 의장 동결 언급", now);
		// Truly brand-new event
		NewsHeadline brandNew = new NewsHeadline("월스트리트저널(미국기업)", "Nvidia Unveils Next-Gen Robotics Chip", "New chip boosts physical AI.", now);
		// Same-run near-duplicate of brandNew from another outlet
		NewsHeadline sameRunDup = new NewsHeadline("한경 글로벌마켓", "엔비디아 차세대 로봇 칩 공개…피지컬AI 기대", "엔비디아 반도체 로봇 신제품", now);

		ClassifiedNews classified = AiReportServiceImpl.classifyFreshVsOngoingHeadlines(
				List.of(crossLingualOngoing, brandNew, sameRunDup), prior);

		assertThat(classified.brandNew()).containsExactly(brandNew);
		assertThat(classified.ongoingFollowUps()).containsExactly(crossLingualOngoing);
		assertThat(classified.sameRunDuplicateDropped()).isEqualTo(1);
		assertThat(classified.allReused()).isFalse();
	}

	@Test
	void focusAnglesDifferAcrossWeekdays() {
		Set<String> angles = Set.of(
				AiReportServiceImpl.focusAngleFor(DayOfWeek.MONDAY, ReportType.DAILY_BRIEF),
				AiReportServiceImpl.focusAngleFor(DayOfWeek.TUESDAY, ReportType.DAILY_BRIEF),
				AiReportServiceImpl.focusAngleFor(DayOfWeek.WEDNESDAY, ReportType.DAILY_BRIEF),
				AiReportServiceImpl.focusAngleFor(DayOfWeek.THURSDAY, ReportType.DAILY_BRIEF),
				AiReportServiceImpl.focusAngleFor(DayOfWeek.FRIDAY, ReportType.DAILY_BRIEF));
		assertThat(angles).hasSize(5);
	}

	@Test
	@SuppressWarnings("unchecked")
	void krDailyBriefSnapshotSeparatesBrandNewAndOngoingTopicsAndInjectsBenchmarksAndDcRatio() {
		Instant now = Instant.parse("2026-12-17T07:05:00Z"); // 2026-12-17 16:05 KST (Thursday)
		Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);

		AiReportRepository reportRepo = mock(AiReportRepository.class);
		InvestorProfileRepository profileRepo = mock(InvestorProfileRepository.class);
		InstrumentRepository instrumentRepo = mock(InstrumentRepository.class);
		DashboardService dashboardService = mock(DashboardService.class);
		InstrumentInsightService insightService = mock(InstrumentInsightService.class);
		GeminiReportClient geminiClient = mock(GeminiReportClient.class);
		KisClient kisClient = mock(KisClient.class);
		TossInvestClient tossClient = mock(TossInvestClient.class);
		MarketNewsRssClient rssClient = mock(MarketNewsRssClient.class);
		DiscordNotificationSender discordSender = mock(DiscordNotificationSender.class);

		// Morning US brief (8h ago) already covered Fed rate hold in English
		AiReport prevReport = AiReport.builder()
				.reportDate(LocalDate.of(2026, 12, 17))
				.reportType(ReportType.MORNING_BRIEF)
				.status(ReportStatus.GENERATING)
				.modelName("gemini-flash-latest")
				.marketDataSource(ReportDataSource.KIS_ONLY)
				.createdAt(now.minusSeconds(8 * 3600))
				.build();
		ReflectionTestUtils.setField(prevReport, "id", 10L);
		prevReport.complete(
				"gemini-flash-latest",
				ReportDataSource.KIS_ONLY,
				"나스닥100 +1.2% 상승 마감",
				"{\"headline\":\"나스닥100 +1.2% 상승 마감\",\"overallSummary\":\"요약\",\"marketContext\":\"맥락\",\"riskAlerts\":[{\"severity\":\"LOW\",\"title\":\"미국 중앙은행 금리 동결\",\"detail\":\"동결\"}],\"holdingAnalyses\":[],\"actionChecklist\":[\"미국 대표 지수 적립 유지\"]}",
				"{\"brandNewHeadlines\":[{\"source\":\"월스트리트저널(시장)\",\"title\":\"Fed Holds Interest Rates Steady\",\"summary\":\"Rates unchanged\"}]}",
				now.minusSeconds(8 * 3600));
		when(reportRepo.findTop20ByOrderByCreatedAtDesc()).thenReturn(List.of(prevReport));
		when(profileRepo.findById(any())).thenReturn(Optional.empty());

		Instrument sp500 = Instrument.builder()
				.symbol("360750").name("TIGER 미국S&P500").market(Market.KRX).instrumentType(InstrumentType.ETF)
				.tradingCurrency("KRW").underlyingAssetClass(AssetClass.EQUITY).exposureRegion(Region.US)
				.fxHedged(false).taxType(TaxType.OTHER_ETF).active(true).build();
		ReflectionTestUtils.setField(sp500, "id", 1L);
		Instrument ktb3y = Instrument.builder()
				.symbol("114460").name("ACE 국고채3년").market(Market.KRX).instrumentType(InstrumentType.ETF)
				.tradingCurrency("KRW").underlyingAssetClass(AssetClass.BOND).exposureRegion(Region.KR)
				.fxHedged(false).taxType(TaxType.OTHER_ETF).active(true).build();
		ReflectionTestUtils.setField(ktb3y, "id", 2L);
		when(instrumentRepo.findAll()).thenReturn(List.of(sp500, ktb3y));

		AccountSummary dcAccount = new AccountSummary(100L, "미래에셋 DC", "미래에셋", AccountType.IRP, AssetGroup.PENSION_INSURANCE, new BigDecimal("1000000"));
		Holding h1 = new Holding(1L, "360750", "TIGER 미국S&P500", Market.KRX, "KRW", Region.US, false,
				100L, "미래에셋 DC", new BigDecimal("70"), new BigDecimal("10000"), new BigDecimal("10100"),
				LocalDate.of(2026, 12, 17), false, MarketDataSource.KIS, OffsetDateTime.now(ZoneOffset.UTC),
				new BigDecimal("708000"), new BigDecimal("700000"), new BigDecimal("8000"), new BigDecimal("1.14"),
				null, null, new BigDecimal("70.80"), new BigDecimal("7000"), new BigDecimal("1.00"));
		Holding h2 = new Holding(2L, "114460", "ACE 국고채3년", Market.KRX, "KRW", Region.KR, false,
				100L, "미래에셋 DC", new BigDecimal("3"), new BigDecimal("100000"), new BigDecimal("97333"),
				LocalDate.of(2026, 12, 17), false, MarketDataSource.KIS, OffsetDateTime.now(ZoneOffset.UTC),
				new BigDecimal("292000"), new BigDecimal("300000"), new BigDecimal("-8000"), new BigDecimal("-2.67"),
				null, null, new BigDecimal("29.20"), new BigDecimal("-1000"), new BigDecimal("-0.34"));

		DashboardResponse dashboard = new DashboardResponse(
				new Summary(new BigDecimal("1000000"), BigDecimal.ZERO, new BigDecimal("1000000"), null, null, null, null),
				new Performance(null, null, null, null, null, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("1000000")),
				null,
				List.of(),
				new Exposure(List.of(), List.of(), List.of()),
				List.of(),
				List.of(h1, h2),
				List.of(dcAccount),
				List.of(),
				new Freshness(null, null, 0, null, List.of()),
				OffsetDateTime.now(ZoneOffset.UTC));
		when(dashboardService.getDashboard(anyString(), anyString())).thenReturn(dashboard);
		when(kisClient.isConfigured()).thenReturn(true);
		when(kisClient.fetchDomesticQuote("069500")).thenReturn(new KisQuote(new BigDecimal("35000"), new BigDecimal("0.85")));
		when(kisClient.fetchDomesticQuote("229200")).thenReturn(new KisQuote(new BigDecimal("12500"), new BigDecimal("-0.42")));
		when(rssClient.fetchKrMarketHeadlines(any())).thenReturn(List.of(
				new NewsHeadline("한경 증권", "미 연준 금리 동결 여파로 코스피 혼조", "연준 기준금리 동결 후속", now),
				new NewsHeadline("한경 경제", "현대차 북미 전기차 공장 증설 확정", "신규 투자 발표", now)));

		TransactionTemplate passThroughTx = new TransactionTemplate() {
			@Override
			public <T> T execute(TransactionCallback<T> action) {
				return action.doInTransaction(mock(TransactionStatus.class));
			}
		};

		AiReportServiceImpl service = new AiReportServiceImpl(
				reportRepo, profileRepo, instrumentRepo, dashboardService, insightService,
				geminiClient, kisClient, tossClient, rssClient, discordSender,
				new IntegrationStatus(), passThroughTx, fixedClock, false);

		SnapshotPayload payload = service.buildAnonymizedPortfolioSnapshot(ReportType.DAILY_BRIEF);
		Map<String, Object> root = payload.payload();

		// 1. Pure Korean KR Benchmarks injected & formatted for Discord
		List<Map<String, Object>> krBenchmarks = (List<Map<String, Object>>) root.get("krBenchmarks");
		assertThat(krBenchmarks).hasSize(2);
		assertThat(payload.benchmarkLines()).anyMatch(line -> line.contains("코스피200 지수") && line.contains("+0.85%"));

		// 2. DC 70% risk ratio calculated accurately (70.8% -> warning = true)
		Map<String, Object> dcRisk = (Map<String, Object>) root.get("dcRiskSummary");
		assertThat((BigDecimal) dcRisk.get("dcRiskAssetPct")).isEqualByComparingTo("70.8");
		assertThat(dcRisk.get("dcRiskLimitWarning")).isEqualTo(true);

		// 3. Cross-lingual Fed topic moved to ongoingFollowUpHeadlines; Hyundai news stays in brandNewKrHeadlines
		List<Map<String, Object>> brandNewKr = (List<Map<String, Object>>) root.get("brandNewKrHeadlines");
		assertThat(brandNewKr).hasSize(1);
		assertThat(brandNewKr.get(0).get("title")).isEqualTo("현대차 북미 전기차 공장 증설 확정");

		List<Map<String, Object>> ongoing = (List<Map<String, Object>>) root.get("ongoingFollowUpHeadlines");
		assertThat(ongoing).hasSize(1);
		assertThat(ongoing.get(0).get("title")).isEqualTo("미 연준 금리 동결 여파로 코스피 혼조");

		// 4. Previous briefing memory & Thursday focus angle injected
		List<Map<String, Object>> memory = (List<Map<String, Object>>) root.get("alreadyCoveredBriefings");
		assertThat(memory).hasSize(1);
		assertThat(memory.get(0).get("headline")).isEqualTo("나스닥100 +1.2% 상승 마감");
		assertThat(root.get("dailyFocusAngle").toString()).contains("목요일 관점");

		// 5. Startup recovery marks leftover GENERATING reports as FAILED
		AiReport stuck = AiReport.builder()
				.reportDate(LocalDate.of(2026, 12, 17))
				.reportType(ReportType.MORNING_BRIEF)
				.status(ReportStatus.GENERATING)
				.modelName("gemini-flash-latest")
				.marketDataSource(ReportDataSource.KIS_ONLY)
				.createdAt(now.minusSeconds(300))
				.build();
		when(reportRepo.findByStatus(ReportStatus.GENERATING)).thenReturn(List.of(stuck));
		service.recoverStuckGeneratingReports();
		assertThat(stuck.getStatus()).isEqualTo(ReportStatus.FAILED);
		assertThat(stuck.getErrorMessage()).contains("재시작");
	}

	@Test
	@SuppressWarnings("unchecked")
	void reusesCachedMarketRadarBenchmarksWithoutDuplicateKisCalls() {
		Instant now = Instant.parse("2026-12-18T00:00:00Z");
		Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);

		AiReportRepository reportRepo = mock(AiReportRepository.class);
		InvestorProfileRepository profileRepo = mock(InvestorProfileRepository.class);
		InstrumentRepository instrumentRepo = mock(InstrumentRepository.class);
		DashboardService dashboardService = mock(DashboardService.class);
		InstrumentInsightService insightService = mock(InstrumentInsightService.class);
		MarketRadarService radarService = mock(MarketRadarService.class);
		GeminiReportClient geminiClient = mock(GeminiReportClient.class);
		KisClient kisClient = mock(KisClient.class);
		TossInvestClient tossClient = mock(TossInvestClient.class);
		MarketNewsRssClient rssClient = mock(MarketNewsRssClient.class);
		DiscordNotificationSender discordSender = mock(DiscordNotificationSender.class);

		when(reportRepo.findTop20ByOrderByCreatedAtDesc()).thenReturn(List.of());
		when(profileRepo.findById(any())).thenReturn(Optional.empty());
		when(instrumentRepo.findAll()).thenReturn(List.of());
		when(kisClient.isConfigured()).thenReturn(true);
		when(rssClient.fetchUsMarketHeadlines(any())).thenReturn(List.of());
		when(rssClient.fetchKrMarketHeadlines(any())).thenReturn(List.of());

		DashboardResponse emptyDashboard = new DashboardResponse(
				new Summary(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, null, null, null, null),
				new Performance(null, null, null, null, null, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO),
				null, List.of(), new Exposure(List.of(), List.of(), List.of()), List.of(), List.of(), List.of(), List.of(),
				new Freshness(null, null, 0, null, List.of()), OffsetDateTime.now(ZoneOffset.UTC));
		when(dashboardService.getDashboard(anyString())).thenReturn(emptyDashboard);
		when(dashboardService.getDashboard(anyString(), anyString())).thenReturn(emptyDashboard);

		MarketRadarResponse cachedRadar = new MarketRadarResponse(
				true,
				List.of(new RadarQuoteItem("SPY", "미국 S&P500", "지수", Market.AMEX, "USD",
						new BigDecimal("605.10"), new BigDecimal("1.25"), null, false, false, null)),
				List.of(),
				List.of(),
				List.of(new RadarQuoteItem("069500", "코스피200", "지수", Market.KRX, "KRW",
						new BigDecimal("35200"), new BigDecimal("-0.65"), null, false, false, null)),
				List.of(),
				List.of(),
				List.of(),
				OffsetDateTime.now(ZoneOffset.UTC));
		when(radarService.getMarketRadar(false)).thenReturn(cachedRadar);

		TransactionTemplate passThroughTx = new TransactionTemplate() {
			@Override
			public <T> T execute(TransactionCallback<T> action) {
				return action.doInTransaction(mock(TransactionStatus.class));
			}
		};

		AiReportServiceImpl service = new AiReportServiceImpl(
				reportRepo, profileRepo, instrumentRepo, dashboardService, insightService, radarService,
				geminiClient, kisClient, tossClient, rssClient, discordSender,
				new IntegrationStatus(), passThroughTx, fixedClock, false, null);

		SnapshotPayload morning = service.buildMorningCommuteSnapshot();
		List<Map<String, Object>> usBench = (List<Map<String, Object>>) morning.payload().get("usBenchmarks");
		assertThat(usBench).hasSize(1);
		assertThat(usBench.get(0).get("symbol")).isEqualTo("SPY");
		assertThat(morning.benchmarkLines()).anyMatch(line -> line.contains("미국 S&P500") && line.contains("+1.25%"));

		SnapshotPayload daily = service.buildAnonymizedPortfolioSnapshot(ReportType.DAILY_BRIEF);
		List<Map<String, Object>> krBench = (List<Map<String, Object>>) daily.payload().get("krBenchmarks");
		assertThat(krBench).hasSize(1);
		assertThat(krBench.get(0).get("symbol")).isEqualTo("069500");
		assertThat(daily.benchmarkLines()).anyMatch(line -> line.contains("코스피200") && line.contains("-0.65%"));

		verify(kisClient, never()).fetchOverseasQuote(any(), anyString());
		verify(kisClient, never()).fetchDomesticQuote(anyString());
	}
	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void savesAndSendsOnlySuccessfulDirectionWhenOtherDirectionFails(boolean us) {
		Instant now = Instant.parse("2026-12-18T07:05:00Z");
		ReportType type = us ? ReportType.MORNING_BRIEF : ReportType.DAILY_BRIEF;
		BriefingDirection successful = us ? BriefingDirection.BEARISH : BriefingDirection.BULLISH;
		BriefingDirection failed = us ? BriefingDirection.BULLISH : BriefingDirection.BEARISH;
		AiReportRepository reports = mock(AiReportRepository.class);
		when(reports.save(any())).thenAnswer(call -> {
			AiReport report = call.getArgument(0);
			ReflectionTestUtils.setField(report, "id", 45L);
			when(reports.findById(45L)).thenReturn(Optional.of(report));
			return report;
		});
		DashboardService dashboard = mock(DashboardService.class);
		DashboardResponse empty = new DashboardResponse(
				new Summary(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, null, null, null, null),
				new Performance(null, null, null, null, null, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO),
				null, List.of(), new Exposure(List.of(), List.of(), List.of()), List.of(), List.of(), List.of(), List.of(),
				new Freshness(null, null, 0, null, List.of()), OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
		when(dashboard.getDashboard(anyString())).thenReturn(empty);
		when(dashboard.getDashboard(anyString(), anyString())).thenReturn(empty);
		GeminiReportClient gemini = mock(GeminiReportClient.class);
		when(gemini.isConfigured()).thenReturn(true);
		when(gemini.modelName()).thenReturn("flash");
		when(gemini.generateDirection(eq(type), eq(failed), anyString())).thenThrow(new IllegalStateException("timeout"));
		String quoteId = us ? "NASDAQ/EXMP" : "KRX/001234";
		when(gemini.generateDirection(eq(type), eq(successful), anyString())).thenReturn(new GeneratedDirection(
				"flash-lite", List.of(new DirectionItem(quoteId, "N1", us ? "가상종목 전망 하향" : "가상종목 전망 상향",
						"전망 변경은 예상 이익에 영향을 줄 수 있습니다.", "다음 실적 발표")), null));
		MarketRadarService radar = mock(MarketRadarService.class);
		RadarQuoteItem quote = new RadarQuoteItem(us ? "EXMP" : "001234", "가상종목", "테스트",
				us ? Market.NASDAQ : Market.KRX, us ? "USD" : "KRW", BigDecimal.TEN,
				new BigDecimal(us ? "-5.2" : "4.2"), null, false, false, null);
		when(radar.getMarketRadar(false)).thenReturn(new MarketRadarResponse(true,
				List.of(), us ? List.of(quote) : List.of(), List.of(), List.of(), us ? List.of() : List.of(quote),
				List.of(), List.of(), OffsetDateTime.ofInstant(now, ZoneOffset.UTC)));
		MarketNewsRssClient news = mock(MarketNewsRssClient.class);
		NewsHeadline article = new NewsHeadline("가상 출처", "가상종목 분기 전망 발표", "가상종목 전망 변경",
				Instant.parse(us ? "2026-12-17T18:00:00Z" : "2026-12-18T04:00:00Z"), "https://example.test/report");
		when(news.fetchUsMarketHeadlines(any())).thenReturn(List.of(article));
		when(news.fetchKrMarketHeadlines(any())).thenReturn(List.of(article));
		DiscordNotificationSender discord = mock(DiscordNotificationSender.class);
		when(discord.isConfigured()).thenReturn(true);
		TransactionTemplate tx = new TransactionTemplate() {
			@Override
			public <T> T execute(TransactionCallback<T> action) {
				return action.doInTransaction(mock(TransactionStatus.class));
			}
		};
		AiReportServiceImpl service = new AiReportServiceImpl(reports, mock(InvestorProfileRepository.class),
				mock(InstrumentRepository.class), dashboard, mock(InstrumentInsightService.class), radar, gemini,
				mock(KisClient.class), mock(TossInvestClient.class), news, discord,
				new IntegrationStatus(), tx, Clock.fixed(now, ZoneOffset.UTC), false, null);

		var result = service.startReportGeneration(type, true);
		assertThat(result.status()).isEqualTo(ReportStatus.READY);
		var sides = result.content().directionalBriefings();
		var ready = us ? sides.bearish() : sides.bullish();
		var unsuccessful = us ? sides.bullish() : sides.bearish();
		assertThat(unsuccessful.errorMessage()).isNotBlank();
		assertThat(ready.errorMessage()).isNull();
		assertThat(ready.model()).isEqualTo("flash-lite");
		assertThat(ready.items()).singleElement().satisfies(item -> {
			assertThat(item.symbol()).isEqualTo(quote.symbol());
			assertThat(item.sources()).singleElement().satisfies(source -> assertThat(source.url()).isEqualTo(article.url()));
		});
		ArgumentCaptor<String> inputs = ArgumentCaptor.forClass(String.class);
		verify(gemini, times(2)).generateDirection(eq(type), any(), inputs.capture());
		assertThat(inputs.getAllValues()).allMatch(inputs.getValue()::equals);
		ArgumentCaptor<DiscordEmbedMessage> deliveries = ArgumentCaptor.forClass(DiscordEmbedMessage.class);
		verify(discord).send(deliveries.capture(), eq(false));
		assertThat(deliveries.getValue().title()).contains(us ? "미장 · 악재" : "국장 · 호재");
		assertThat(deliveries.getValue().fields()).anyMatch(field -> field.value().contains(article.url()));

		// The same report can still be stored when Discord fails on the first of two deliveries.
		doReturn(new GeneratedDirection("flash", List.of(), null)).when(gemini).generateDirection(eq(type), eq(failed), anyString());
		doAnswer(call -> {
			DiscordEmbedMessage message = call.getArgument(0);
			if (message.title().contains("호재")) {
				throw new IllegalStateException("Discord unavailable");
			}
			return null;
		}).when(discord).send(any(), eq(false));
		var both = service.startReportGeneration(type, true);
		assertThat(both.status()).isEqualTo(ReportStatus.READY);
		verify(discord, times(3)).send(any(), eq(false));

		doThrow(new IllegalStateException("timeout")).when(gemini).generateDirection(eq(type), any(), anyString());
		var neither = service.startReportGeneration(type, true);
		assertThat(neither.status()).isEqualTo(ReportStatus.FAILED);
		verify(discord, times(3)).send(any(), eq(false));
	}
}
