package com.myhome.backend.domain.portfolio.scheduler;

import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.PriceSyncScope;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.service.AiReportService;
import com.myhome.backend.domain.portfolio.service.AlertService;
import com.myhome.backend.domain.portfolio.service.MarketDataSyncService;
import com.myhome.backend.domain.portfolio.service.MarketRadarService;
import com.myhome.backend.domain.portfolio.service.SnapshotService;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Market-data collection, daily snapshot, and scheduled AI briefs. Without API keys every collector/report logs once
 * and skips; registering the keys and redeploying is enough to start execution (no code change).
 */
@Slf4j
@Component
public class PortfolioCollectScheduler {

	private static final String SEOUL = "Asia/Seoul";
	private static final ZoneId SEOUL_ZONE = ZoneId.of(SEOUL);
	private static final ZoneId NEW_YORK_ZONE = ZoneId.of("America/New_York");

	private final MarketDataSyncService syncService;
	private final SnapshotService snapshotService;
	private final AiReportService aiReportService;
	private final MarketRadarService marketRadarService;
	private final AlertService alertService;

	@Autowired
	public PortfolioCollectScheduler(
			MarketDataSyncService syncService,
			SnapshotService snapshotService,
			AiReportService aiReportService,
			MarketRadarService marketRadarService,
			AlertService alertService
	) {
		this.syncService = syncService;
		this.snapshotService = snapshotService;
		this.aiReportService = aiReportService;
		this.marketRadarService = marketRadarService;
		this.alertService = alertService;
	}

	public PortfolioCollectScheduler(
			MarketDataSyncService syncService,
			SnapshotService snapshotService,
			AiReportService aiReportService
	) {
		this(syncService, snapshotService, aiReportService, null, null);
	}

	public PortfolioCollectScheduler(MarketDataSyncService syncService, SnapshotService snapshotService) {
		this(syncService, snapshotService, null, null, null);
	}

	/** Every five minutes, through ten minutes after the regular close. */
	@Scheduled(cron = "${portfolio.schedule.kr-prices:0 */5 9-15 * * MON-FRI}", zone = SEOUL)
	public void collectDomesticPrices() {
		collectSession(Market.KRX, ZonedDateTime.now(SEOUL_ZONE));
	}

	/** New York time handles daylight saving; only NASDAQ/NYSE/AMEX instruments are supported. */
	@Scheduled(cron = "${portfolio.schedule.us-intraday:0 */5 9-16 * * MON-FRI}", zone = "America/New_York")
	public void collectUsIntradayPrices() {
		collectSession(Market.NASDAQ, ZonedDateTime.now(NEW_YORK_ZONE));
	}

	void collectSession(Market market, ZonedDateTime now) {
		syncService.collectScheduledSession(market, now);
	}

	/** 07:00 KST Tue-Sat = after the US close of Mon-Fri; stored under the US trading date. */
	@Scheduled(cron = "${portfolio.schedule.us-prices:0 0 7 * * TUE-SAT}", zone = SEOUL)
	public void collectUsPrices() {
		syncService.collectScheduledPrices(PriceSyncScope.US);
	}

	/**
	 * 07:05 KST, and 09:35 on weekends when the quiet hours last longer: Saturday carries Friday's US session. The other
	 * runs only matter if Discord was down.
	 */
	@Scheduled(cron = "${portfolio.schedule.held-alerts:0 5/30 7-10 * * *}", zone = SEOUL)
	public void sendHeldAlerts() {
		if (alertService != null) {
			alertService.sendHeldAlerts();
		}
	}

	/** Every ten minutes: the dollar trades until 02:00 KST, and the US session runs into Saturday morning. */
	@Scheduled(cron = "${portfolio.schedule.fx:0 3/10 * * * MON-SAT}", zone = SEOUL)
	public void collectFxRates() {
		syncService.collectScheduledFxRates();
	}

	/** 17:45 KST weekdays: fills any missed past trading-day closes via KIS daily candles right before 18:00 snapshot. */
	@Scheduled(cron = "${portfolio.schedule.price-backfill:0 45 17 * * MON-FRI}", zone = SEOUL)
	public void backfillMissingPrices() {
		syncService.backfillMissingPricesScheduled();
	}

	/**
	 * 18:00 KST: after KRX after-hours trading ends (the official 15:30 close is already final). Capturing freezes
	 * the day: entries made before it become read-only, so later is friendlier for same-day corrections.
	 */
	@Scheduled(cron = "${portfolio.schedule.snapshot:0 0 18 * * MON-FRI}", zone = SEOUL)
	public void captureSnapshot() {
		boolean captured = snapshotService.captureIfChanged(LocalDate.now(SEOUL_ZONE));
		log.info("Portfolio snapshot {}.", captured ? "captured" : "skipped (no changes since the last one)");
	}

	/** 07:40 KST weekdays: pre-warm market radar cache right before 07:45 morning commute briefing. */
	@Scheduled(cron = "${portfolio.schedule.radar-warm-morning:0 40 7 * * MON-FRI}", zone = SEOUL)
	public void warmMorningMarketRadar() {
		if (marketRadarService != null) {
			marketRadarService.warmMarketRadarAsync();
		}
	}

	/** 07:45 KST weekdays: morning commute US/KR overnight market & holdings briefing. */
	@Scheduled(cron = "${portfolio.schedule.morning-brief:0 45 7 * * MON-FRI}", zone = SEOUL)
	public void generateMorningBrief() {
		if (aiReportService != null) {
			aiReportService.generateScheduledMorningBrief();
		}
	}

	/** 16:00 KST weekdays: pre-warm market radar cache right before 16:05 KR daily close briefing. */
	@Scheduled(cron = "${portfolio.schedule.radar-warm-afternoon:0 0 16 * * MON-FRI}", zone = SEOUL)
	public void warmAfternoonMarketRadar() {
		if (marketRadarService != null) {
			marketRadarService.warmMarketRadarAsync();
		}
	}

	/** 16:05 KST weekdays: after KRX close price is finalized, generates daily brief and pushes to Discord. */
	@Scheduled(cron = "${portfolio.schedule.daily-brief:0 5 16 * * MON-FRI}", zone = SEOUL)
	public void generateDailyBrief() {
		if (aiReportService != null) {
			aiReportService.generateScheduledDailyBrief();
		}
	}

	/** 10:00 KST Saturday: after Friday US close is collected at 07:00, generates weekly deep AI report. */
	@Scheduled(cron = "${portfolio.schedule.weekly-report:0 0 10 * * SAT}", zone = SEOUL)
	public void generateWeeklyReport() {
		if (aiReportService != null) {
			aiReportService.generateScheduledWeeklyReport();
		}
	}
}
