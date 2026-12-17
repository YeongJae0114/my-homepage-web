package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class PortfolioMarketCalendarTest {

	@Test
	void recognizesKrxFixedSubstituteLunarAndYearEndHolidays() {
		// 2026 Seollal (Mon-Wed)
		assertThat(PortfolioMarketCalendar.isTradingDay(Market.KRX, LocalDate.of(2026, 2, 16))).isFalse();
		assertThat(PortfolioMarketCalendar.isTradingDay(Market.KRX, LocalDate.of(2026, 2, 17))).isFalse();
		assertThat(PortfolioMarketCalendar.isTradingDay(Market.KRX, LocalDate.of(2026, 2, 18))).isFalse();
		// Clamping Tue 2026-02-17 walks back over Mon + weekend to Fri 2026-02-13
		assertThat(PortfolioMarketCalendar.clampToTradingDay(Market.KRX, LocalDate.of(2026, 2, 17)))
				.isEqualTo(LocalDate.of(2026, 2, 13));

		// Substitute holidays in 2026 (Mar 1 Sun -> Mar 2 Mon, Aug 15 Sat -> Aug 17 Mon, Oct 3 Sat -> Oct 5 Mon)
		assertThat(PortfolioMarketCalendar.isHoliday(Market.KRX, LocalDate.of(2026, 3, 2))).isTrue();
		assertThat(PortfolioMarketCalendar.isHoliday(Market.KRX, LocalDate.of(2026, 8, 17))).isTrue();
		assertThat(PortfolioMarketCalendar.isHoliday(Market.KRX, LocalDate.of(2026, 10, 5))).isTrue();
		// Labor Day (May 1) & KRX year-end closing (Dec 31)
		assertThat(PortfolioMarketCalendar.isHoliday(Market.KRX, LocalDate.of(2026, 5, 1))).isTrue();
		assertThat(PortfolioMarketCalendar.isHoliday(Market.KRX, LocalDate.of(2026, 12, 31))).isTrue();
		// 2028 Dec 31 is Sunday -> year-end closing is Fri Dec 29
		assertThat(PortfolioMarketCalendar.isHoliday(Market.KRX, LocalDate.of(2028, 12, 29))).isTrue();

		// Normal KRX trading day
		assertThat(PortfolioMarketCalendar.isTradingDay(Market.KRX, LocalDate.of(2026, 12, 16))).isTrue();
	}

	@Test
	void recognizesUsExchangeHolidaysIncludingGoodFridayAndObservedDates() {
		assertThat(PortfolioMarketCalendar.isHoliday(Market.NASDAQ, LocalDate.of(2026, 1, 1))).isTrue();  // New Year's Day
		assertThat(PortfolioMarketCalendar.isHoliday(Market.NASDAQ, LocalDate.of(2026, 1, 19))).isTrue(); // MLK Day
		assertThat(PortfolioMarketCalendar.isHoliday(Market.NASDAQ, LocalDate.of(2026, 2, 16))).isTrue(); // Presidents' Day
		assertThat(PortfolioMarketCalendar.isHoliday(Market.NASDAQ, LocalDate.of(2026, 4, 3))).isTrue();  // Good Friday
		assertThat(PortfolioMarketCalendar.isHoliday(Market.NASDAQ, LocalDate.of(2026, 5, 25))).isTrue(); // Memorial Day
		assertThat(PortfolioMarketCalendar.isHoliday(Market.NASDAQ, LocalDate.of(2026, 6, 19))).isTrue(); // Juneteenth
		assertThat(PortfolioMarketCalendar.isHoliday(Market.NASDAQ, LocalDate.of(2026, 7, 3))).isTrue();  // Jul 4 observed (Sat -> Fri)
		assertThat(PortfolioMarketCalendar.isHoliday(Market.NASDAQ, LocalDate.of(2026, 9, 7))).isTrue();  // Labor Day
		assertThat(PortfolioMarketCalendar.isHoliday(Market.NASDAQ, LocalDate.of(2026, 11, 26))).isTrue(); // Thanksgiving
		assertThat(PortfolioMarketCalendar.isHoliday(Market.NASDAQ, LocalDate.of(2026, 12, 25))).isTrue(); // Christmas

		// Jul 6 2026 (Mon) is a normal US trading day; clamping Jul 3 observed holiday walks back to Thu Jul 2
		assertThat(PortfolioMarketCalendar.isTradingDay(Market.NASDAQ, LocalDate.of(2026, 7, 6))).isTrue();
		assertThat(PortfolioMarketCalendar.clampToTradingDay(Market.NASDAQ, LocalDate.of(2026, 7, 3)))
				.isEqualTo(LocalDate.of(2026, 7, 2));
	}
}
