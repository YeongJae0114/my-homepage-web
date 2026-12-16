package com.myhome.backend.domain.portfolio.scheduler;

import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.PriceSyncScope;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.service.MarketDataSyncService;
import com.myhome.backend.domain.portfolio.service.SnapshotService;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Market-data collection and the daily snapshot. Without API keys every collector logs once and skips;
 * registering the keys and redeploying is enough to start collection (no code change).
 * ponytail: no exchange holiday calendar. On a holiday KIS returns the previous close, stored under the
 * holiday's date (a flat day); the snapshot job skips days where nothing changed.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PortfolioCollectScheduler {

	private static final String SEOUL = "Asia/Seoul";
	private static final ZoneId SEOUL_ZONE = ZoneId.of(SEOUL);
	private static final ZoneId NEW_YORK_ZONE = ZoneId.of("America/New_York");

	private final MarketDataSyncService syncService;
	private final SnapshotService snapshotService;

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

	/** Eximbank publishes around 11:00 KST on business days. */
	@Scheduled(cron = "${portfolio.schedule.fx:0 30 11 * * MON-FRI}", zone = SEOUL)
	public void collectFxRates() {
		syncService.collectScheduledFxRates();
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
}
