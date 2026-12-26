package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient.ChatTurn;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient.GeneratedAdvice;
import com.myhome.backend.domain.portfolio.client.IntegrationStatus;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient.NewsHeadline;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient.StockNewsQuery;
import com.myhome.backend.domain.portfolio.client.OpenAiClient;
import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.AdvisorAskRequest;
import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.AdvisorContextSummary;
import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.AdvisorThreadDetailResponse;
import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.AdvisorThreadSummaryResponse;
import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.InvestorProfileRequest;
import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.InvestorProfileResponse;
import com.myhome.backend.domain.portfolio.dto.AlertDtos.NotificationLogResponse;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.AccountSummary;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.DashboardResponse;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.ExposureItem;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.Holding;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;
import com.myhome.backend.domain.portfolio.dto.PortfolioNumbers;
import com.myhome.backend.domain.portfolio.entity.Account.AccountType;
import com.myhome.backend.domain.portfolio.entity.AdvisorMessage;
import com.myhome.backend.domain.portfolio.entity.AdvisorMessage.MessageStatus;
import com.myhome.backend.domain.portfolio.entity.AdvisorMessage.Role;
import com.myhome.backend.domain.portfolio.entity.AdvisorThread;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.AssetClass;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.InvestorProfile;
import com.myhome.backend.domain.portfolio.entity.NotificationLog;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.DeliveryStatus;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.EventType;
import com.myhome.backend.domain.portfolio.repository.AdvisorMessageRepository;
import com.myhome.backend.domain.portfolio.repository.AdvisorThreadRepository;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.InvestorProfileRepository;
import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@Service
public class AdvisorServiceImpl implements AdvisorService {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final Set<AssetClass> SAFE_ASSET_CLASSES = Set.of(AssetClass.BOND, AssetClass.CASH_LIKE);
	private static final BigDecimal DC_RISK_WARNING_THRESHOLD = new BigDecimal("68.0");
	private static final int MAX_HISTORY_MESSAGES = 8;
	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	private final InvestorProfileRepository profileRepository;
	private final AdvisorThreadRepository threadRepository;
	private final AdvisorMessageRepository messageRepository;
	private final InstrumentRepository instrumentRepository;
	private final DashboardService dashboardService;
	private final InstrumentInsightService insightService;
	private final MarketNewsRssClient newsClient;
	private final GeminiReportClient geminiClient;
	private final OpenAiClient openAiClient;
	private final AiUsageService usageService;
	private final DiscordNotificationSender discordSender;
	private final TransactionTemplate txTemplate;
	private final Clock clock;
	private final boolean asyncExecution;
	private final AtomicBoolean asking = new AtomicBoolean(false);
	private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "portfolio-ai-advisor");
		thread.setDaemon(true);
		return thread;
	});

	@Autowired
	public AdvisorServiceImpl(
			InvestorProfileRepository profileRepository,
			AdvisorThreadRepository threadRepository,
			AdvisorMessageRepository messageRepository,
			InstrumentRepository instrumentRepository,
			DashboardService dashboardService,
			InstrumentInsightService insightService,
			MarketNewsRssClient newsClient,
			GeminiReportClient geminiClient,
			OpenAiClient openAiClient,
			AiUsageService usageService,
			DiscordNotificationSender discordSender,
			PlatformTransactionManager transactionManager
	) {
		this(profileRepository, threadRepository, messageRepository, instrumentRepository,
				dashboardService, insightService, newsClient, geminiClient, openAiClient, usageService, discordSender,
				new TransactionTemplate(transactionManager), Clock.systemUTC(), true);
	}

	AdvisorServiceImpl(
			InvestorProfileRepository profileRepository,
			AdvisorThreadRepository threadRepository,
			AdvisorMessageRepository messageRepository,
			InstrumentRepository instrumentRepository,
			DashboardService dashboardService,
			InstrumentInsightService insightService,
			MarketNewsRssClient newsClient,
			GeminiReportClient geminiClient,
			OpenAiClient openAiClient,
			AiUsageService usageService,
			DiscordNotificationSender discordSender,
			TransactionTemplate txTemplate,
			Clock clock,
			boolean asyncExecution
	) {
		this.profileRepository = profileRepository;
		this.threadRepository = threadRepository;
		this.messageRepository = messageRepository;
		this.instrumentRepository = instrumentRepository;
		this.dashboardService = dashboardService;
		this.insightService = insightService;
		this.newsClient = newsClient;
		this.geminiClient = geminiClient;
		this.openAiClient = openAiClient;
		this.usageService = usageService;
		this.discordSender = discordSender;
		this.txTemplate = txTemplate;
		this.clock = clock;
		this.asyncExecution = asyncExecution;
	}

	@EventListener(ApplicationReadyEvent.class)
	void recoverStuckGeneratingMessages() {
		Instant now = clock.instant();
		txTemplate.executeWithoutResult(status -> {
			List<AdvisorMessage> stuck = messageRepository.findByStatus(MessageStatus.GENERATING);
			if (!stuck.isEmpty()) {
				for (AdvisorMessage msg : stuck) {
					msg.fail("서버 재시작으로 중단되었습니다. 다시 질문해 주세요.", now);
				}
				log.warn("Recovered {} stuck GENERATING advisor message(s) on startup.", stuck.size());
			}
		});
	}

	@PreDestroy
	void shutdown() {
		executor.shutdownNow();
	}

	@Override
	public InvestorProfileResponse getProfile() {
		InvestorProfile profile = loadOrDefaultProfile();
		CoachContextBundle bundle = buildCoachContext(profile, false);
		return InvestorProfileResponse.from(profile, bundle.summary());
	}

	@Override
	public InvestorProfileResponse updateProfile(InvestorProfileRequest request) {
		Instant now = clock.instant();
		InvestorProfile saved = txTemplate.execute(status -> {
			InvestorProfile entity = profileRepository.findById(InvestorProfile.SINGLETON_ID)
					.orElseGet(() -> InvestorProfile.defaultProfile(now));
			entity.update(
					request.monthlyContributionKrw(),
					request.horizon(),
					request.riskTolerance(),
					StringUtils.hasText(request.investmentGoal()) ? request.investmentGoal().trim() : null,
					now);
			return profileRepository.save(entity);
		});
		CoachContextBundle bundle = buildCoachContext(saved, false);
		return InvestorProfileResponse.from(saved, bundle.summary());
	}

	@Override
	public List<AdvisorThreadSummaryResponse> getThreads() {
		return txTemplate.execute(status -> threadRepository.findTop30ByOrderByUpdatedAtDesc().stream()
				.map(AdvisorThreadSummaryResponse::from)
				.toList());
	}

	@Override
	public AdvisorThreadDetailResponse getThread(Long threadId) {
		return txTemplate.execute(status -> {
			AdvisorThread thread = threadRepository.findById(threadId)
					.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "상담 내역을 찾을 수 없습니다"));
			List<AdvisorMessage> messages = messageRepository.findByThreadIdOrderByIdAsc(threadId);
			return AdvisorThreadDetailResponse.from(thread, messages);
		});
	}

	@Override
	public void deleteThread(Long threadId) {
		txTemplate.executeWithoutResult(status -> {
			if (!threadRepository.existsById(threadId)) {
				throw new ResponseStatusException(HttpStatus.NOT_FOUND, "상담 내역을 찾을 수 없습니다");
			}
			threadRepository.deleteById(threadId);
		});
	}

	@Override
	public AdvisorThreadDetailResponse ask(AdvisorAskRequest request) {
		if (!openAiClient.isConfigured() && !geminiClient.isConfigured()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "OPENAI_API_KEY 또는 GEMINI_API_KEY가 설정되지 않았습니다");
		}
		String provider = openAiClient.isConfigured() ? IntegrationStatus.OPENAI : IntegrationStatus.GEMINI;
		if (usageService.isExhausted(provider)) {
			throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, usageService.exhaustedMessage(provider));
		}
		if (!asking.compareAndSet(false, true)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "코치가 이전 질문에 답변을 작성 중입니다. 잠시만 기다려 주세요.");
		}

		PendingTurn pending;
		try {
			Instant now = clock.instant();
			pending = txTemplate.execute(status -> {
				AdvisorThread thread;
				if (request.threadId() != null) {
					thread = threadRepository.findById(request.threadId())
							.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "상담 스레드를 찾을 수 없습니다"));
					thread.touch(now);
				} else {
					thread = threadRepository.save(new AdvisorThread(request.question(), now));
				}

				List<AdvisorMessage> prior = messageRepository.findByThreadIdOrderByIdAsc(thread.getId());
				List<ChatTurn> history = prior.stream()
						.filter(m -> m.getStatus() == MessageStatus.READY && StringUtils.hasText(m.getContentMarkdown()))
						.skip(Math.max(0, prior.size() - MAX_HISTORY_MESSAGES))
						.map(m -> new ChatTurn(m.getRole().name(), m.getContentMarkdown()))
						.toList();

				messageRepository.save(AdvisorMessage.userMessage(thread.getId(), request.question(), now));
				AdvisorMessage assistantMsg = messageRepository.save(
						AdvisorMessage.pendingAssistant(thread.getId(),
								openAiClient.isConfigured() ? openAiClient.modelName() : geminiClient.modelName(), now));
				List<AdvisorMessage> allMessages = messageRepository.findByThreadIdOrderByIdAsc(thread.getId());
				return new PendingTurn(thread.getId(), assistantMsg.getId(), history,
						AdvisorThreadDetailResponse.from(thread, allMessages));
			});
		} catch (RuntimeException exception) {
			asking.set(false);
			throw exception;
		}

		Runnable job = () -> {
			try {
				completeTurn(pending.threadId(), pending.assistantMessageId(), pending.history(), request.question().trim());
			} finally {
				asking.set(false);
			}
		};

		if (asyncExecution) {
			executor.submit(job);
			return pending.initialDetail();
		} else {
			job.run();
			return getThread(pending.threadId());
		}
	}

	@Override
	public NotificationLogResponse shareMessageToDiscord(Long messageId) {
		if (!discordSender.isConfigured()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "DISCORD_WEBHOOK_URL이 설정되지 않았습니다");
		}
		AdvisorMessage message = txTemplate.execute(status -> messageRepository.findById(messageId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "메시지를 찾을 수 없습니다")));
		if (message.getRole() != Role.ASSISTANT || message.getStatus() != MessageStatus.READY) {
			throw new LedgerValidationException("완료된 코치 답변만 Discord로 전송할 수 있습니다");
		}
		AdvisorThread thread = txTemplate.execute(status -> threadRepository.findById(message.getThreadId()).orElse(null));
		String title = "🧑‍💼 [AI 투자 코치 조언] " + (thread == null ? "포트폴리오 상담" : thread.getTitle());

		NotificationLog sent = discordSender.send(new DiscordEmbedMessage(
				EventType.ADVISOR_SHARE,
				null,
				null,
				title,
				message.getContentMarkdown(),
				DiscordNotificationSender.COLOR_REPORT_EMERALD,
				List.of()), true);
		if (sent.getStatus() == DeliveryStatus.FAILED) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Discord 전송 실패: " + sent.getErrorMessage());
		}
		return NotificationLogResponse.from(sent);
	}

	private void completeTurn(Long threadId, Long assistantMessageId, List<ChatTurn> history, String question) {
		try {
			InvestorProfile profile = loadOrDefaultProfile();
			CoachContextBundle context = buildCoachContext(profile, true);
			context.payload().put("recentNews", recentNews(question, context.stocks()));
			String contextJson = JSON.writeValueAsString(context.payload());
			// The coach is GPT's job. Gemini answers only until a GPT key is registered; it is not a silent fallback.
			GeneratedAdvice advice = openAiClient.isConfigured()
					? openAiClient.generateAdvisorAdvice(contextJson, history, question)
					: geminiClient.generateAdvisorAdvice(contextJson, history, question);
			Instant now = clock.instant();
			txTemplate.executeWithoutResult(status -> {
				messageRepository.findById(assistantMessageId)
						.ifPresent(msg -> msg.complete(advice.modelUsed(), advice.markdown(), now));
				threadRepository.findById(threadId).ifPresent(t -> t.touch(now));
			});
		} catch (RuntimeException exception) {
			log.warn("Advisor turn #{} failed: {}", assistantMessageId, exception.getMessage());
			Instant now = clock.instant();
			txTemplate.executeWithoutResult(status -> messageRepository.findById(assistantMessageId)
					.ifPresent(msg -> msg.fail(exception.getMessage(), now)));
		}
	}

	private InvestorProfile loadOrDefaultProfile() {
		Instant now = clock.instant();
		return txTemplate.execute(status -> profileRepository.findById(InvestorProfile.SINGLETON_ID)
				.orElseGet(() -> InvestorProfile.defaultProfile(now)));
	}

	/**
	 * Builds the Korean-rule-aware coaching snapshot:
	 * - Anonymized accounts (ISA / IRP / BROKERAGE)
	 * - IRP (DC/IRP pension) risk-asset vs safe-asset ratio against Korea's 70% risk-asset limit
	 * - Multi-account consolidated holdings (total quantity, weighted avg buy price, combined portfolio weight)
	 * - Optional price, valuation, market comparison and investor flow figures when generating advice
	 */
	CoachContextBundle buildCoachContext(InvestorProfile profile, boolean includeCandleInsights) {
		DashboardResponse dashboard = dashboardService.getDashboard("3M");
		Map<Long, Instrument> instrumentMap = txTemplate.execute(status -> instrumentRepository.findAll().stream()
				.collect(Collectors.toMap(Instrument::getId, Function.identity())));
		Map<Long, AccountSummary> accountMap = dashboard.accounts().stream()
				.collect(Collectors.toMap(AccountSummary::id, Function.identity()));

		// 1. Pension (IRP / DC) 70% risk-asset vs 30% safe-asset calculation
		BigDecimal dcTotalKrw = BigDecimal.ZERO;
		for (AccountSummary acc : dashboard.accounts()) {
			if (acc.accountType() == AccountType.IRP) {
				dcTotalKrw = dcTotalKrw.add(acc.valueKrw());
			}
		}
		BigDecimal dcRiskHoldingsKrw = BigDecimal.ZERO;
		for (Holding h : dashboard.holdings()) {
			AccountSummary acc = accountMap.get(h.accountId());
			if (acc != null && acc.accountType() == AccountType.IRP) {
				Instrument inst = instrumentMap.get(h.instrumentId());
				boolean isSafe = inst != null && SAFE_ASSET_CLASSES.contains(inst.getUnderlyingAssetClass());
				if (!isSafe) {
					dcRiskHoldingsKrw = dcRiskHoldingsKrw.add(h.marketValueKrw());
				}
			}
		}
		BigDecimal dcRiskPct = null;
		BigDecimal dcSafePct = null;
		boolean dcWarning = false;
		if (dcTotalKrw.signum() > 0) {
			dcRiskPct = dcRiskHoldingsKrw.multiply(BigDecimal.valueOf(100))
					.divide(dcTotalKrw, 1, RoundingMode.HALF_UP);
			dcSafePct = BigDecimal.valueOf(100).subtract(dcRiskPct);
			dcWarning = dcRiskPct.compareTo(DC_RISK_WARNING_THRESHOLD) >= 0;
		}

		// 2. Consolidated holdings across accounts (e.g. TIGER S&P500 in ISA + DC)
		Map<Long, ConsolidatedAcc> consolidatedMap = new LinkedHashMap<>();
		for (Holding h : dashboard.holdings()) {
			AccountSummary acc = accountMap.get(h.accountId());
			String accType = acc == null ? "UNKNOWN" : acc.accountType().name();
			consolidatedMap.computeIfAbsent(h.instrumentId(), id -> new ConsolidatedAcc(h))
					.add(h, accType);
		}

		BigDecimal totalHoldingValue = dashboard.holdings().stream()
				.map(Holding::marketValueKrw)
				.reduce(BigDecimal.ZERO, BigDecimal::add);

		String topName = null;
		BigDecimal topWeight = null;
		List<Map<String, Object>> consolidatedList = new ArrayList<>();
		for (ConsolidatedAcc c : consolidatedMap.values().stream()
				.sorted(Comparator.comparing((ConsolidatedAcc x) -> x.marketValueKrw).reversed())
				.toList()) {
			BigDecimal combinedWeight = totalHoldingValue.signum() > 0
					? c.marketValueKrw.multiply(BigDecimal.valueOf(100)).divide(totalHoldingValue, 2, RoundingMode.HALF_UP)
					: null;
			if (topName == null) {
				topName = c.name;
				topWeight = combinedWeight;
			}
			BigDecimal weightedAvgLocal = c.quantity.signum() > 0
					? c.costLocalApprox.divide(c.quantity, 2, RoundingMode.HALF_UP)
					: null;
			BigDecimal combinedReturnPct = c.costKrw.signum() > 0
					? c.unrealizedProfitKrw.multiply(BigDecimal.valueOf(100)).divide(c.costKrw, 2, RoundingMode.HALF_UP)
					: null;

			Map<String, Object> row = new LinkedHashMap<>();
			row.put("symbol", c.symbol);
			row.put("name", c.name);
			row.put("market", c.market);
			row.put("tradingCurrency", c.currency);
			row.put("exposureRegion", c.region);
			Instrument inst = instrumentMap.get(c.instrumentId);
			if (inst != null) {
				row.put("assetClass", inst.getUnderlyingAssetClass().name());
				row.put("taxType", inst.getTaxType().name());
			}
			row.put("totalQuantity", PortfolioNumbers.plain(c.quantity));
			row.put("weightedAvgBuyPriceLocal", weightedAvgLocal);
			row.put("currentPriceLocal", c.closePrice);
			row.put("priceDate", c.priceDate);
			row.put("totalCostKrw", c.costKrw);
			row.put("totalMarketValueKrw", c.marketValueKrw);
			row.put("unrealizedProfitKrw", c.unrealizedProfitKrw);
			row.put("returnRatePct", combinedReturnPct);
			if (c.fxEffectKrw != null) {
				row.put("priceEffectPct", PortfolioNumbers.share(c.unrealizedProfitKrw.subtract(c.fxEffectKrw), c.costKrw));
				row.put("fxEffectPct", PortfolioNumbers.share(c.fxEffectKrw, c.costKrw));
			}
			row.put("combinedPortfolioWeightPct", combinedWeight);
			row.put("heldInAccountTypes", c.byAccountType);

			if (includeCandleInsights) {
				try {
					InstrumentInsightResponse insight = insightService.getInsight(c.instrumentId);
					if (insight.metrics() != null) {
						row.put("candleMetrics", insight.metrics());
					}
					addFigures(row, insight);
				} catch (RuntimeException ignored) {
				}
			}
			consolidatedList.add(row);
		}

		BigDecimal usExposurePct = dashboard.exposure().byRegion().stream()
				.filter(item -> "US".equals(item.key()))
				.map(ExposureItem::weightPercent)
				.findFirst()
				.orElse(BigDecimal.ZERO);

		AdvisorContextSummary summary = new AdvisorContextSummary(
				PortfolioNumbers.krw(dashboard.summary().netWorth()),
				usExposurePct,
				PortfolioNumbers.krw(dcTotalKrw),
				dcRiskPct,
				dcSafePct,
				dcWarning,
				topName,
				topWeight);

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("asOfDate", LocalDate.ofInstant(clock.instant(), SEOUL));
		payload.put("investorProfile", Map.of(
				"monthlyContributionKrw", profile.getMonthlyContributionKrw(),
				"horizon", profile.getHorizon().name(),
				"riskTolerance", profile.getRiskTolerance().name(),
				"investmentGoal", profile.getInvestmentGoal() == null ? "" : profile.getInvestmentGoal()));
		payload.put("portfolioSummary", dashboard.summary());
		payload.put("koreanPensionDcRuleStatus", Map.of(
				"dcTotalValueKrw", dcTotalKrw,
				"dcRiskAssetPct", dcRiskPct == null ? 0 : dcRiskPct,
				"dcSafeAssetPct", dcSafePct == null ? 0 : dcSafePct,
				"legalRiskAssetLimitPct", 70,
				"dcRiskLimitNearOrExceeded", dcWarning));
		payload.put("accountsByType", dashboard.accounts().stream()
				.map(a -> Map.of("accountType", a.accountType().name(), "group", a.group().name(), "valueKrw", a.valueKrw()))
				.toList());
		payload.put("exposure", dashboard.exposure());
		payload.put("consolidatedHoldings", consolidatedList);

		List<StockNewsQuery> stocks = new ArrayList<>();
		consolidatedMap.values().stream()
				.sorted(Comparator.comparing((ConsolidatedAcc c) -> c.marketValueKrw).reversed())
				.forEach(c -> stocks.add(new StockNewsQuery(c.symbol, c.name, Market.KRX.name().equals(c.market))));

		List<Map<String, Object>> watchlist = new ArrayList<>();
		for (Instrument inst : instrumentMap.values()) {
			if (!inst.isActive() || !inst.isWatched() || consolidatedMap.containsKey(inst.getId())) {
				continue;
			}
			Map<String, Object> w = new LinkedHashMap<>();
			w.put("symbol", inst.getSymbol());
			w.put("name", inst.getName());
			w.put("market", inst.getMarket().name());
			w.put("tradingCurrency", inst.getTradingCurrency());
			if (StringUtils.hasText(inst.getWatchMemo())) {
				w.put("watchMemo", inst.getWatchMemo());
			}
			if (includeCandleInsights) {
				try {
					InstrumentInsightResponse insight = insightService.getInsight(inst.getId());
					if (insight.metrics() != null && insight.metrics().latestClose() != null) {
						w.put("latestCloseLocal", insight.metrics().latestClose());
						w.put("return20dPct", insight.metrics().return20dPct());
					}
					addFigures(w, insight);
				} catch (RuntimeException ignored) {
				}
			}
			watchlist.add(w);
			stocks.add(new StockNewsQuery(inst.getSymbol(), inst.getName(), inst.getMarket() == Market.KRX));
		}
		if (!watchlist.isEmpty()) {
			payload.put("myWatchlist", watchlist);
		}

		return new CoachContextBundle(summary, payload, stocks);
	}

	private static void addFigures(Map<String, Object> row, InstrumentInsightResponse insight) {
		if (insight.warnings() != null && !insight.warnings().isEmpty()) {
			row.put("warnings", insight.warnings());
		}
		if (insight.investorFlow() != null) {
			row.put("investorFlow", insight.investorFlow());
		}
		if (insight.valuation() != null) {
			row.put("valuation", insight.valuation());
		}
		if (insight.marketComparison() != null) {
			row.put("marketComparison", insight.marketComparison());
		}
	}

	/** Titles only: enough to point at a cause, and cheap to send. An answer without news beats no answer. */
	private List<Map<String, String>> recentNews(String question, List<StockNewsQuery> stocks) {
		try {
			List<NewsHeadline> headlines = new ArrayList<>(
					newsClient.fetchStockSpecificHeadlines(askedFirst(question, stocks), 2, 8));
			headlines.addAll(newsClient.fetchKrMarketHeadlines(stocks.stream().map(StockNewsQuery::name).toList()));
			return headlines.stream().map(news -> Map.of(
					"source", String.valueOf(news.source()),
					"title", String.valueOf(news.title()),
					"publishedAt", String.valueOf(news.publishedAt()))).toList();
		} catch (RuntimeException exception) {
			log.warn("Coach news lookup failed: {}", exception.getMessage());
			return List.of();
		}
	}

	/** The news client reads only the first few stocks, so the ones named in the question go to the front. */
	static List<StockNewsQuery> askedFirst(String question, List<StockNewsQuery> stocks) {
		String asked = squeeze(question);
		return stocks.stream()
				.sorted(Comparator.comparing((StockNewsQuery stock) ->
						!asked.contains(squeeze(stock.name())) && !asked.contains(squeeze(stock.symbol()))))
				.toList();
	}

	private static String squeeze(String text) {
		return text.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
	}

	/** stocks: holdings from the largest, then the watchlist. */
	record CoachContextBundle(AdvisorContextSummary summary, Map<String, Object> payload, List<StockNewsQuery> stocks) {
	}

	private record PendingTurn(
			Long threadId,
			Long assistantMessageId,
			List<ChatTurn> history,
			AdvisorThreadDetailResponse initialDetail
	) {
	}

	private static final class ConsolidatedAcc {
		final Long instrumentId;
		final String symbol;
		final String name;
		final String market;
		final String currency;
		final String region;
		final BigDecimal closePrice;
		final LocalDate priceDate;
		/** Null for won-traded stocks. */
		BigDecimal fxEffectKrw;
		BigDecimal quantity = BigDecimal.ZERO;
		BigDecimal costLocalApprox = BigDecimal.ZERO;
		BigDecimal costKrw = BigDecimal.ZERO;
		BigDecimal marketValueKrw = BigDecimal.ZERO;
		BigDecimal unrealizedProfitKrw = BigDecimal.ZERO;
		final Map<String, BigDecimal> byAccountType = new HashMap<>();

		ConsolidatedAcc(Holding first) {
			this.instrumentId = first.instrumentId();
			this.symbol = first.symbol();
			this.name = first.name();
			this.market = first.market().name();
			this.currency = first.tradingCurrency();
			this.region = first.exposureRegion().name();
			this.closePrice = first.closePrice();
			this.priceDate = first.priceDate();
		}

		void add(Holding h, String accountType) {
			this.quantity = this.quantity.add(h.quantity());
			this.costLocalApprox = this.costLocalApprox.add(h.avgPriceLocal().multiply(h.quantity()));
			this.costKrw = this.costKrw.add(h.costKrw());
			this.marketValueKrw = this.marketValueKrw.add(h.marketValueKrw());
			this.unrealizedProfitKrw = this.unrealizedProfitKrw.add(h.unrealizedProfit());
			if (h.fxEffect() != null) {
				this.fxEffectKrw = this.fxEffectKrw == null ? h.fxEffect() : this.fxEffectKrw.add(h.fxEffect());
			}
			this.byAccountType.merge(accountType, h.marketValueKrw(), BigDecimal::add);
		}
	}
}
