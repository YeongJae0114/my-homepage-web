package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.myhome.backend.domain.portfolio.client.KisClient.KisDailyPrice;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient.GeneratedReport;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.MarketSpotlight;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.RiskAlert;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.StructuredReportContent;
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
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class AiReportQualityAndDeduplicationTest {

	@Test
	void freeTierInputKeepsMarketDataButDropsPersonalFigures() {
		Map<String, Object> safe = AiReportServiceImpl.withoutPersonalFigures(Map.of(
				"usBenchmarks", List.of("market"),
				"investorProfile", Map.of("goal", "private"),
				"dcRiskSummary", Map.of("ratio", 70),
				"myHoldings", List.of(Map.of("symbol", "AAA", "avgPriceLocal", 1, "returnRatePct", 2, "weightPct", 3)),
				"myWatchlist", List.of(Map.of("symbol", "BBB", "watchMemo", "private")),
				"alreadyCoveredBriefings", List.of(
						Map.of("reportType", "DAILY_BRIEF", "headline", "private"),
						Map.of("reportType", "MORNING_BRIEF", "headline", "market", "previousActions", List.of("private")))));

		assertThat(safe.toString()).doesNotContain("private", "Price", "Pct").contains("AAA", "BBB", "market");
		assertThat(safe).doesNotContainKeys("investorProfile", "dcRiskSummary");
	}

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
				null, null, new BigDecimal("70.80"), new BigDecimal("7000"), new BigDecimal("1.00"), null);
		Holding h2 = new Holding(2L, "114460", "ACE 국고채3년", Market.KRX, "KRW", Region.KR, false,
				100L, "미래에셋 DC", new BigDecimal("3"), new BigDecimal("100000"), new BigDecimal("97333"),
				LocalDate.of(2026, 12, 17), false, MarketDataSource.KIS, OffsetDateTime.now(ZoneOffset.UTC),
				new BigDecimal("292000"), new BigDecimal("300000"), new BigDecimal("-8000"), new BigDecimal("-2.67"),
				null, null, new BigDecimal("29.20"), new BigDecimal("-1000"), new BigDecimal("-0.34"), null);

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
				List.of(), List.of(), new Freshness(null, null, 0, null, List.of()),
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
				List.of(), List.of(), new Freshness(null, null, 0, null, List.of()), OffsetDateTime.now(ZoneOffset.UTC));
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
				reportRepo, profileRepo, instrumentRepo, dashboardService, insightService, radarService, null,
				geminiClient, kisClient, tossClient, rssClient, discordSender,
				new IntegrationStatus(), passThroughTx, fixedClock, false);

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
	@EnumSource(value = ReportType.class, names = {"MORNING_BRIEF", "DAILY_BRIEF"})
	void savesOneReportAndSendsEachTopicEvenIfOneFails(ReportType type) {
		Instant now = Instant.parse("2026-12-18T07:05:00Z");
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
				List.of(), List.of(), new Freshness(null, null, 0, null, List.of()), OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
		when(dashboard.getDashboard(anyString())).thenReturn(empty);
		when(dashboard.getDashboard(anyString(), anyString())).thenReturn(empty);
		GeminiReportClient gemini = mock(GeminiReportClient.class);
		when(gemini.isConfigured()).thenReturn(true);
		when(gemini.modelName()).thenReturn("flash");
		StructuredReportContent combined = new StructuredReportContent("가상 시장 브리핑", "시장 흐름 종합", "시장 맥락",
				"후속", "세 줄 요약", List.of(new RiskAlert("MEDIUM", "BULLISH", "호재 제목", "호재 근거", List.of("N1"), null),
						new RiskAlert("HIGH", "BEARISH", "악재 제목", "악재 근거", List.of("N1"), null)), List.of(), List.of(),
				List.of(new MarketSpotlight("AAA", "가상 상승주", "시험", "BULLISH", "+3%", "전망 상향", "계좌 영향", List.of("N1"), null),
						new MarketSpotlight("BBB", "가상 하락주", "시험", "BEARISH", "-2%", "전망 하향", "계좌 영향", List.of("N1"), null)),
				List.of("추가 확인"));
		when(gemini.generateReportWithMeta(eq(type), anyString())).thenReturn(new GeneratedReport("flash", combined));
		DiscordNotificationSender discord = mock(DiscordNotificationSender.class);
		when(discord.isConfigured()).thenReturn(true);
		doAnswer(call -> {
			DiscordEmbedMessage message = call.getArgument(0);
			if (message.title().contains("호재")) {
				throw new IllegalStateException("Discord unavailable");
			}
			return null;
		}).when(discord).send(any(), eq(false));
		TransactionTemplate tx = new TransactionTemplate() {
			@Override
			public <T> T execute(TransactionCallback<T> action) {
				return action.doInTransaction(mock(TransactionStatus.class));
			}
		};
		MarketNewsRssClient news = mock(MarketNewsRssClient.class);
		List<NewsHeadline> headlines = List.of(new NewsHeadline("시험 신문", "가상 뉴스", "", now, "https://news.test/1"));
		when(news.fetchUsMarketHeadlines(any())).thenReturn(headlines);
		when(news.fetchKrMarketHeadlines(any())).thenReturn(headlines);
		MarketRadarService radar = mock(MarketRadarService.class);
		List<RadarQuoteItem> movers = List.of(
				new RadarQuoteItem("AAA", "가상 상승주", "시험", Market.KRX, "KRW", BigDecimal.TEN, new BigDecimal("3"), null, false, false, null),
				new RadarQuoteItem("BBB", "가상 하락주", "시험", Market.KRX, "KRW", BigDecimal.TEN, new BigDecimal("-2"), null, false, false, null));
		when(radar.getMarketRadar(anyBoolean())).thenReturn(new MarketRadarResponse(
				true, List.of(), movers, List.of(), List.of(), movers, List.of(), List.of(), OffsetDateTime.ofInstant(now, ZoneOffset.UTC)));
		AiReportServiceImpl service = new AiReportServiceImpl(reports, mock(InvestorProfileRepository.class),
				mock(InstrumentRepository.class), dashboard, mock(InstrumentInsightService.class), radar, null, gemini,
				mock(KisClient.class), mock(TossInvestClient.class), news, discord,
				new IntegrationStatus(), tx, Clock.fixed(now, ZoneOffset.UTC), false);

		var result = service.startReportGeneration(type, true);

		assertThat(result.status()).isEqualTo(ReportStatus.READY);
		assertThat(result.content().removedCount()).isZero();
		assertThat(result.content().riskAlerts()).hasSize(2);
		ArgumentCaptor<String> input = ArgumentCaptor.forClass(String.class);
		verify(gemini).generateReportWithMeta(eq(type), input.capture());
		assertThat(input.getValue()).doesNotContain("stockEvidence");
		ArgumentCaptor<DiscordEmbedMessage> deliveries = ArgumentCaptor.forClass(DiscordEmbedMessage.class);
		verify(discord, times(4)).send(deliveries.capture(), eq(false));
		var summary = deliveries.getAllValues().get(0);
		var bullish = deliveries.getAllValues().get(1);
		var bearish = deliveries.getAllValues().get(2);
		var mine = deliveries.getAllValues().get(3);
		String market = type == ReportType.MORNING_BRIEF ? "미장" : "국장";
		assertThat(bullish.title()).startsWith("[시장 조사] " + market + " 호재");
		assertThat(bearish.title()).startsWith("[시장 조사] " + market + " 악재");
		assertThat(summary.title()).startsWith("[시장 조사] " + market + " 요약");
		assertThat(mine.title()).startsWith("[내 주식] " + market + " 요약");
		assertThat(mine.fields()).extracting(field -> field.value())
				.containsExactly("• 추가 확인", "• 가상 상승주: 계좌 영향\n• 가상 하락주: 계좌 영향");
		assertThat(summary.description()).contains("가상 시장 브리핑", "시장 흐름 종합");
		assertThat(summary.fields()).extracting(field -> field.value()).contains("세 줄 요약", "시장 맥락", "후속")
				.noneMatch(value -> value.contains("추가 확인") || value.contains("계좌 영향"));
		assertThat(bullish.fields().get(0).value()).contains("근거: 시험 신문", "https://news.test/1");
		assertThat(bullish.reportId()).isEqualTo(result.id());
		assertThat(bearish.reportId()).isEqualTo(result.id());
		assertThat(bullish.fields()).extracting(field -> field.value()).anyMatch(value -> value.contains("전망 상향"))
				.noneMatch(value -> value.contains("악재 근거") || value.contains("전망 하향"));
		assertThat(bearish.fields()).extracting(field -> field.value()).anyMatch(value -> value.contains("전망 하향"))
				.noneMatch(value -> value.contains("호재 근거") || value.contains("전망 상향"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void weeklyReportRebuildsTheWeeksNewsAndIndexChangesAndHolidayMorningsAreSkipped() {
		// Tuesday 2026-09-08 07:45 KST: the previous US session was Labor Day.
		Instant now = Instant.parse("2026-09-07T22:45:00Z");
		AiReportRepository reports = mock(AiReportRepository.class);
		AiReport stored = mock(AiReport.class);
		when(stored.getReportType()).thenReturn(ReportType.DAILY_BRIEF);
		when(stored.getReportDate()).thenReturn(LocalDate.of(2026, 9, 4));
		when(stored.getInputSnapshotJson()).thenReturn("""
				{"brandNewKrHeadlines":[{"id":"N1","source":"시험 신문","title":"지난주 반도체 수출 증가","summary":""}]}""");
		when(reports.findByStatusAndReportDateGreaterThanEqualOrderByCreatedAtAsc(any(), any())).thenReturn(List.of(stored));
		DashboardService dashboard = mock(DashboardService.class);
		when(dashboard.getDashboard(anyString(), anyString())).thenReturn(new DashboardResponse(
				new Summary(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, null, null, null, null),
				new Performance(null, null, null, null, null, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO),
				null, List.of(), new Exposure(List.of(), List.of(), List.of()), List.of(), List.of(), List.of(), List.of(),
				List.of(), List.of(), new Freshness(null, null, 0, null, List.of()), OffsetDateTime.ofInstant(now, ZoneOffset.UTC)));
		KisClient kis = mock(KisClient.class);
		when(kis.isConfigured()).thenReturn(true);
		when(kis.fetchDomesticDailyPrices(eq("069500"), any(), any())).thenReturn(List.of(
				new KisDailyPrice(LocalDate.of(2026, 9, 7), new BigDecimal("102")),
				new KisDailyPrice(LocalDate.of(2026, 8, 31), new BigDecimal("100"))));
		GeminiReportClient gemini = mock(GeminiReportClient.class);
		when(gemini.isConfigured()).thenReturn(true);
		TransactionTemplate tx = new TransactionTemplate() {
			@Override
			public <T> T execute(TransactionCallback<T> action) {
				return action.doInTransaction(mock(TransactionStatus.class));
			}
		};
		AiReportServiceImpl service = new AiReportServiceImpl(reports, mock(InvestorProfileRepository.class),
				mock(InstrumentRepository.class), dashboard, mock(InstrumentInsightService.class), gemini, kis,
				mock(TossInvestClient.class), mock(MarketNewsRssClient.class), mock(DiscordNotificationSender.class),
				new IntegrationStatus(), tx, Clock.fixed(now, ZoneOffset.UTC), false);

		service.generateScheduledMorningBrief();
		verify(reports, never()).save(any());

		Map<String, Object> weekly = service.buildAnonymizedPortfolioSnapshot(ReportType.WEEKLY).payload();
		assertThat((List<Map<String, Object>>) weekly.get("weeklyHeadlines")).singleElement()
				.satisfies(row -> assertThat(row).containsEntry("title", "지난주 반도체 수출 증가").containsEntry("reportDate", "2026-09-04"));
		assertThat((List<Map<String, Object>>) weekly.get("weeklyBenchmarks")).singleElement()
				.satisfies(row -> assertThat(row.get("weeklyChangePct")).isEqualTo(new BigDecimal("2.00")));
	}

	@Test
	void scheduledBriefingRetriesOnceAfterFailureAndAlertsDiscordOnlyIfRetryAlsoFails() {
		// Wednesday 2026-12-16 07:45 KST (non-holiday US session)
		Instant now = Instant.parse("2026-12-15T22:45:00Z");
		AiReportRepository reports = mock(AiReportRepository.class);
		List<AiReport> savedReports = new ArrayList<>();
		when(reports.save(any(AiReport.class))).thenAnswer(inv -> {
			AiReport entity = inv.getArgument(0);
			ReflectionTestUtils.setField(entity, "id", (long) (savedReports.size() + 1));
			savedReports.add(entity);
			return entity;
		});
		when(reports.findById(any())).thenAnswer(inv -> {
			Long id = inv.getArgument(0);
			return savedReports.stream().filter(r -> id.equals(r.getId())).findFirst();
		});
		when(reports.findTop20ByOrderByCreatedAtDesc()).thenReturn(List.of());
		when(reports.existsByReportTypeAndReportDateAndStatus(any(), any(), eq(ReportStatus.READY))).thenReturn(false);

		DashboardService dashboard = mock(DashboardService.class);
		DashboardResponse emptyDashboard = new DashboardResponse(
				new Summary(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, null, null, null, null),
				new Performance(null, null, null, null, null, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO),
				null, List.of(), new Exposure(List.of(), List.of(), List.of()), List.of(), List.of(), List.of(), List.of(),
				List.of(), List.of(), new Freshness(null, null, 0, null, List.of()), OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
		when(dashboard.getDashboard(anyString())).thenReturn(emptyDashboard);
		when(dashboard.getDashboard(anyString(), anyString())).thenReturn(emptyDashboard);

		GeminiReportClient gemini = mock(GeminiReportClient.class);
		when(gemini.isConfigured()).thenReturn(true);
		when(gemini.modelName()).thenReturn("gemini-flash-latest");
		when(gemini.generateReportWithMeta(eq(ReportType.MORNING_BRIEF), anyString()))
				.thenThrow(new IllegalStateException("Gemini 503 overload"));

		DiscordNotificationSender discord = mock(DiscordNotificationSender.class);
		when(discord.isConfigured()).thenReturn(true);

		TransactionTemplate tx = new TransactionTemplate() {
			@Override
			public <T> T execute(TransactionCallback<T> action) {
				return action.doInTransaction(mock(TransactionStatus.class));
			}
		};

		AiReportServiceImpl service = new AiReportServiceImpl(
				reports, mock(InvestorProfileRepository.class), mock(InstrumentRepository.class),
				dashboard, mock(InstrumentInsightService.class), null, null, gemini,
				mock(KisClient.class), mock(TossInvestClient.class), mock(MarketNewsRssClient.class), discord,
				new IntegrationStatus(), tx, Clock.fixed(now, ZoneOffset.UTC), false, java.time.Duration.ZERO);
		try {
			service.generateScheduledMorningBrief();
			// Attempt 1 failed -> retried once automatically -> attempt 2 also failed -> Discord failure alert sent ONCE
			assertThat(savedReports).hasSize(2);
			assertThat(savedReports).allSatisfy(r -> assertThat(r.getStatus()).isEqualTo(ReportStatus.FAILED));
			verify(gemini, times(2)).generateReportWithMeta(eq(ReportType.MORNING_BRIEF), anyString());
			verify(discord, times(1)).send(any(DiscordEmbedMessage.class), eq(false));
		} finally {
			service.shutdown();
		}
	}
}
