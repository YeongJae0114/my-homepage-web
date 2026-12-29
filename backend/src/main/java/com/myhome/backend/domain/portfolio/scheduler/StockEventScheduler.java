package com.myhome.backend.domain.portfolio.scheduler;

import com.myhome.backend.domain.portfolio.service.RateDecisionNotifier;
import com.myhome.backend.domain.portfolio.service.StockEventCollector;
import com.myhome.backend.domain.portfolio.service.StockEventNotifier;
import java.time.DayOfWeek;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Schedules, filings and their messages for the stocks the owner holds or watches. */
@Component
@RequiredArgsConstructor
public class StockEventScheduler {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	private final StockEventCollector collector;
	private final StockEventNotifier notifier;
	private final RateDecisionNotifier rateDecisionNotifier;

	/** Every ten minutes, starting at :05 so that filings held overnight go out at 07:05 KST (09:35 on weekends). */
	@Scheduled(cron = "${portfolio.schedule.stock-filings:0 5/10 * * * *}", zone = "Asia/Seoul")
	public void checkFilings() {
		collector.refreshNewStocks();
		if (secAcceptsFilings(ZonedDateTime.now(ZoneId.of("America/New_York")))) {
			collector.pollFilings();
		}
		if (dartAcceptsFilings(ZonedDateTime.now(StockEventScheduler.SEOUL))) {
			collector.pollDomesticFilings();
		}
		notifier.sendFilings();
	}

	/** The SEC takes filings from 06:00 to 22:00 New York time on weekdays. */
	static boolean secAcceptsFilings(ZonedDateTime newYork) {
		return newYork.getDayOfWeek() != DayOfWeek.SATURDAY && newYork.getDayOfWeek() != DayOfWeek.SUNDAY
				&& newYork.getHour() >= 6 && newYork.getHour() <= 22;
	}

	/** Korean filings come in on weekdays, the last exchange notices in the early evening. */
	static boolean dartAcceptsFilings(ZonedDateTime seoul) {
		return seoul.getDayOfWeek() != DayOfWeek.SATURDAY && seoul.getDayOfWeek() != DayOfWeek.SUNDAY
				&& seoul.getHour() >= 7 && seoul.getHour() <= 20;
	}

	@Scheduled(cron = "${portfolio.schedule.stock-schedule:0 30 6 * * *}", zone = "Asia/Seoul")
	public void refreshSchedule() {
		collector.refreshAll();
	}

	/** 07:30, and 09:30 on weekends when the quiet hours last longer. The repeats only matter if Discord was down. */
	@Scheduled(cron = "${portfolio.schedule.stock-digest:0 30 7-10 * * *}", zone = "Asia/Seoul")
	public void sendDigest() {
		notifier.sendDigest();
	}

	@Scheduled(cron = "${portfolio.schedule.stock-digest:0 30 7-10 * * *}", zone = "Asia/Seoul")
	public void announceRateDecision() {
		rateDecisionNotifier.remind(7);
	}

	/** Before the US market opens. The repeats only matter if Discord was down. */
	@Scheduled(cron = "${portfolio.schedule.tonight:0 0 21-23 * * *}", zone = "Asia/Seoul")
	public void sendTonight() {
		notifier.sendTonight();
	}

	@Scheduled(cron = "${portfolio.schedule.tonight:0 0 21-23 * * *}", zone = "Asia/Seoul")
	public void remindRateDecision() {
		rateDecisionNotifier.remind(1);
	}

	/** Sectors rarely change, and finding them takes many calls. */
	@Scheduled(cron = "${portfolio.schedule.stock-sectors:0 20 11 * * SUN}", zone = "Asia/Seoul")
	public void refreshSectors() {
		collector.refreshSectors();
	}
}
