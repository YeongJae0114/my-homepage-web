package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;

/** Regular sessions with KRX / US exchange holiday awareness. Early closes are not inferred from collection time. */
public final class PortfolioMarketHours {

	private PortfolioMarketHours() {
	}

	public static ZoneId zone(Market market) {
		return ZoneId.of(market == Market.KRX ? "Asia/Seoul" : "America/New_York");
	}

	public static boolean isOpen(Market market, ZonedDateTime now) {
		ZonedDateTime local = now.withZoneSameInstant(zone(market));
		return PortfolioMarketCalendar.isTradingDay(market, local.toLocalDate())
				&& !local.toLocalTime().isBefore(open(market))
				&& local.toLocalTime().isBefore(close(market));
	}

	/** The trading day that is running or was the last to run, in the market's own date. */
	public static LocalDate lastSession(Market market, ZonedDateTime now) {
		ZonedDateTime local = now.withZoneSameInstant(zone(market));
		LocalDate day = local.toLocalTime().isBefore(open(market)) ? local.toLocalDate().minusDays(1) : local.toLocalDate();
		return PortfolioMarketCalendar.clampToTradingDay(market, day);
	}

	/** How a session reads from Korea: a US day closes the next Korean morning, so right after it is "last night". */
	public static String dayLabel(Market market, LocalDate session, ZonedDateTime now) {
		ZonedDateTime end = session.atTime(close(market)).atZone(zone(market));
		if (now.isBefore(end)) {
			return "오늘";
		}
		long days = ChronoUnit.DAYS.between(end.withZoneSameInstant(now.getZone()).toLocalDate(), now.toLocalDate());
		if (market != Market.KRX) {
			return days == 0 ? "어젯밤" : dateLabel(session);
		}
		return days == 0 ? "오늘" : days == 1 ? "어제" : dateLabel(session);
	}

	private static String dateLabel(LocalDate session) {
		return "%d/%d 장".formatted(session.getMonthValue(), session.getDayOfMonth());
	}

	public static boolean collectionDue(Market market, ZonedDateTime now) {
		ZonedDateTime local = now.withZoneSameInstant(zone(market));
		LocalTime minute = local.toLocalTime().truncatedTo(ChronoUnit.MINUTES);
		return PortfolioMarketCalendar.isTradingDay(market, local.toLocalDate())
				&& !minute.isBefore(open(market))
				&& !minute.isAfter(close(market).plusMinutes(10));
	}

	public static boolean afterClose(Market market, ZonedDateTime now) {
		return !now.withZoneSameInstant(zone(market)).toLocalTime().isBefore(close(market));
	}

	/** Allow the first 15 minutes after opening; closed sessions and holidays do not demand intraday refreshes. */
	public static boolean collectionDelayed(Market market, ZonedDateTime collectedAt, ZonedDateTime now) {
		ZonedDateTime local = now.withZoneSameInstant(zone(market));
		return PortfolioMarketCalendar.isTradingDay(market, local.toLocalDate())
				&& !local.toLocalTime().isBefore(open(market).plusMinutes(15))
				&& local.toLocalTime().isBefore(close(market))
				&& (collectedAt == null || Duration.between(collectedAt, now).compareTo(Duration.ofMinutes(15)) > 0);
	}

	private static LocalTime open(Market market) {
		return market == Market.KRX ? LocalTime.of(9, 0) : LocalTime.of(9, 30);
	}

	private static LocalTime close(Market market) {
		return market == Market.KRX ? LocalTime.of(15, 30) : LocalTime.of(16, 0);
	}
}
