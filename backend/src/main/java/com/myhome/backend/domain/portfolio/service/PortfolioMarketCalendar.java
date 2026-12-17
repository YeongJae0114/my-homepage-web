package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.Month;
import java.time.temporal.TemporalAdjusters;
import java.util.Map;
import java.util.Set;

/**
 * Exchange trading-day calendar for KRX (South Korea) and US (NYSE / NASDAQ / AMEX).
 * Prevents duplicate flat-price rows on weekday market holidays and determines missing
 * trading days for automatic KIS daily-candle backfill.
 */
public final class PortfolioMarketCalendar {

	/**
	 * KRX lunar holidays, substitute holidays tied to lunar holidays, and nationwide election days (2025-2030).
	 * Fixed solar holidays, their substitute Mondays, and year-end KRX closing are computed algorithmically for any year.
	 */
	private static final Map<Integer, Set<LocalDate>> KRX_VARIABLE_HOLIDAYS = Map.of(
			2025, Set.of(
					LocalDate.of(2025, 1, 27), // 임시공휴일
					LocalDate.of(2025, 1, 28), LocalDate.of(2025, 1, 29), LocalDate.of(2025, 1, 30), // 설날
					LocalDate.of(2025, 5, 6),  // 어린이날·부처님오신날 대체공휴일
					LocalDate.of(2025, 6, 3),  // 제21대 대통령 선거
					LocalDate.of(2025, 10, 6), LocalDate.of(2025, 10, 7), LocalDate.of(2025, 10, 8) // 추석·대체공휴일
			),
			2026, Set.of(
					LocalDate.of(2026, 2, 16), LocalDate.of(2026, 2, 17), LocalDate.of(2026, 2, 18), // 설날
					LocalDate.of(2026, 5, 25), // 부처님오신날 대체공휴일
					LocalDate.of(2026, 6, 3),  // 지방선거
					LocalDate.of(2026, 9, 24), LocalDate.of(2026, 9, 25) // 추석
			),
			2027, Set.of(
					LocalDate.of(2027, 2, 8), LocalDate.of(2027, 2, 9), // 설날·대체공휴일
					LocalDate.of(2027, 5, 13), // 부처님오신날
					LocalDate.of(2027, 9, 14), LocalDate.of(2027, 9, 15), LocalDate.of(2027, 9, 16) // 추석
			),
			2028, Set.of(
					LocalDate.of(2028, 1, 26), LocalDate.of(2028, 1, 27), LocalDate.of(2028, 1, 28), // 설날
					LocalDate.of(2028, 4, 12), // 국회의원 선거
					LocalDate.of(2028, 5, 2),  // 부처님오신날
					LocalDate.of(2028, 10, 2), LocalDate.of(2028, 10, 4), LocalDate.of(2028, 10, 5) // 추석·대체공휴일
			),
			2029, Set.of(
					LocalDate.of(2029, 2, 12), LocalDate.of(2029, 2, 13), LocalDate.of(2029, 2, 14), // 설날
					LocalDate.of(2029, 5, 21), // 부처님오신날 대체공휴일
					LocalDate.of(2029, 9, 21), LocalDate.of(2029, 9, 24) // 추석·대체공휴일
			),
			2030, Set.of(
					LocalDate.of(2030, 2, 4), LocalDate.of(2030, 2, 5), // 설날·대체공휴일
					LocalDate.of(2030, 5, 9),  // 부처님오신날
					LocalDate.of(2030, 6, 12), // 지방선거
					LocalDate.of(2030, 9, 11), LocalDate.of(2030, 9, 12), LocalDate.of(2030, 9, 13) // 추석
			)
	);

	private PortfolioMarketCalendar() {
	}

	public static boolean isWeekend(LocalDate date) {
		DayOfWeek day = date.getDayOfWeek();
		return day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY;
	}

	public static boolean isHoliday(Market market, LocalDate date) {
		if (market == Market.KRX) {
			return isKrxHoliday(date);
		}
		return isUsMarketHoliday(date);
	}

	public static boolean isTradingDay(Market market, LocalDate date) {
		return !isWeekend(date) && !isHoliday(market, date);
	}

	/** Returns {@code date} if it is a trading day, otherwise walks back to the latest trading day. */
	public static LocalDate clampToTradingDay(Market market, LocalDate date) {
		LocalDate cursor = date;
		for (int i = 0; i < 14; i++) {
			if (isTradingDay(market, cursor)) {
				return cursor;
			}
			cursor = cursor.minusDays(1);
		}
		return cursor;
	}

	/** Returns the latest trading day strictly before {@code date}. */
	public static LocalDate previousTradingDay(Market market, LocalDate date) {
		return clampToTradingDay(market, date.minusDays(1));
	}

	static boolean isKrxHoliday(LocalDate date) {
		int year = date.getYear();
		// Fixed non-substitute holidays: New Year's Day, Labor Day (KRX closed), Memorial Day
		if (isDate(date, Month.JANUARY, 1)
				|| isDate(date, Month.MAY, 1)
				|| isDate(date, Month.JUNE, 6)) {
			return true;
		}
		// KRX year-end market closing (final weekday of December)
		if (date.equals(krxYearEndClosing(year))) {
			return true;
		}
		// Solar holidays with Korean substitute-holiday rule (Sat/Sun -> following Monday)
		if (matchesSolarOrSubstitute(date, Month.MARCH, 1)
				|| matchesSolarOrSubstitute(date, Month.MAY, 5)
				|| matchesSolarOrSubstitute(date, Month.AUGUST, 15)
				|| matchesSolarOrSubstitute(date, Month.OCTOBER, 3)
				|| matchesSolarOrSubstitute(date, Month.OCTOBER, 9)
				|| matchesSolarOrSubstitute(date, Month.DECEMBER, 25)) {
			return true;
		}
		return KRX_VARIABLE_HOLIDAYS.getOrDefault(year, Set.of()).contains(date);
	}

	static boolean isUsMarketHoliday(LocalDate date) {
		int year = date.getYear();
		// New Year's Day (Jan 1; if Sunday -> observed Mon Jan 2; NYSE does not close Fri Dec 31 if Sat)
		LocalDate newYear = LocalDate.of(year, Month.JANUARY, 1);
		LocalDate observedNewYear = newYear.getDayOfWeek() == DayOfWeek.SUNDAY ? newYear.plusDays(1) : newYear;
		if (date.equals(observedNewYear)) {
			return true;
		}
		// MLK Jr. Day (3rd Monday of Jan), Washington's Birthday (3rd Monday of Feb)
		if (date.equals(nthWeekday(year, Month.JANUARY, DayOfWeek.MONDAY, 3))
				|| date.equals(nthWeekday(year, Month.FEBRUARY, DayOfWeek.MONDAY, 3))) {
			return true;
		}
		// Good Friday (2 days before Gregorian Easter Sunday)
		if (date.equals(easterSunday(year).minusDays(2))) {
			return true;
		}
		// Memorial Day (last Monday of May), Labor Day (1st Monday of Sep), Thanksgiving (4th Thursday of Nov)
		if (date.equals(lastWeekday(year, Month.MAY, DayOfWeek.MONDAY))
				|| date.equals(nthWeekday(year, Month.SEPTEMBER, DayOfWeek.MONDAY, 1))
				|| date.equals(nthWeekday(year, Month.NOVEMBER, DayOfWeek.THURSDAY, 4))) {
			return true;
		}
		// Fixed-date observed holidays (Sat -> Fri, Sun -> Mon)
		return date.equals(usObserved(LocalDate.of(year, Month.JUNE, 19)))
				|| date.equals(usObserved(LocalDate.of(year, Month.JULY, 4)))
				|| date.equals(usObserved(LocalDate.of(year, Month.DECEMBER, 25)));
	}

	private static boolean isDate(LocalDate date, Month month, int day) {
		return date.getMonth() == month && date.getDayOfMonth() == day;
	}

	private static boolean matchesSolarOrSubstitute(LocalDate date, Month month, int day) {
		LocalDate holiday = LocalDate.of(date.getYear(), month, day);
		if (date.equals(holiday)) {
			return true;
		}
		if (holiday.getDayOfWeek() == DayOfWeek.SATURDAY) {
			return date.equals(holiday.plusDays(2));
		}
		if (holiday.getDayOfWeek() == DayOfWeek.SUNDAY) {
			return date.equals(holiday.plusDays(1));
		}
		return false;
	}

	private static LocalDate krxYearEndClosing(int year) {
		LocalDate dec31 = LocalDate.of(year, Month.DECEMBER, 31);
		return switch (dec31.getDayOfWeek()) {
			case SATURDAY -> dec31.minusDays(1);
			case SUNDAY -> dec31.minusDays(2);
			default -> dec31;
		};
	}

	private static LocalDate usObserved(LocalDate holiday) {
		return switch (holiday.getDayOfWeek()) {
			case SATURDAY -> holiday.minusDays(1);
			case SUNDAY -> holiday.plusDays(1);
			default -> holiday;
		};
	}

	private static LocalDate nthWeekday(int year, Month month, DayOfWeek dayOfWeek, int ordinal) {
		return LocalDate.of(year, month, 1).with(TemporalAdjusters.dayOfWeekInMonth(ordinal, dayOfWeek));
	}

	private static LocalDate lastWeekday(int year, Month month, DayOfWeek dayOfWeek) {
		return LocalDate.of(year, month, 1).with(TemporalAdjusters.lastInMonth(dayOfWeek));
	}

	/** Anonymous Gregorian Easter algorithm (Meeus/Jones/Butcher). */
	static LocalDate easterSunday(int year) {
		int a = year % 19;
		int b = year / 100;
		int c = year % 100;
		int d = b / 4;
		int e = b % 4;
		int f = (b + 8) / 25;
		int g = (b - f + 1) / 3;
		int h = (19 * a + b - d - g + 15) % 30;
		int i = c / 4;
		int k = c % 4;
		int l = (32 + 2 * e + 2 * i - h - k) % 7;
		int m = (a + 11 * h + 22 * l) / 451;
		int month = (h + l - 7 * m + 114) / 31;
		int day = ((h + l - 7 * m + 114) % 31) + 1;
		return LocalDate.of(year, month, day);
	}
}
