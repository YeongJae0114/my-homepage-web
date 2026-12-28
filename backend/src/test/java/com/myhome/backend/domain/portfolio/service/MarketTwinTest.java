package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction.TransactionType;
import com.myhome.backend.domain.portfolio.service.MarketTwin.Result;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class MarketTwinTest {

	private static final LocalDate D1 = LocalDate.of(2026, 9, 7);
	private static final LocalDate D2 = LocalDate.of(2026, 10, 7);
	private static final LocalDate D3 = LocalDate.of(2026, 11, 7);
	private static final LocalDate NOW = LocalDate.of(2026, 12, 24);
	private static final NavigableMap<LocalDate, BigDecimal> INDEX = closes(D1, "100", D2, "200", D3, "250", NOW, "300");

	@Test
	void putsTheSameMoneyIntoTheIndexOnTheSameDays() {
		// Index units: 1,000 / 100 = 10, then 1,000 / 200 = 5. Half is sold at 250 (7.5 units), half is held at 300.
		Result result = MarketTwin.compare(List.of(
				trade(TransactionType.BUY, D1, "10", "1000", "1"),
				trade(TransactionType.BUY, D2, "10", "1000", "1"),
				trade(TransactionType.SELL, D3, "10", "1500", "1")),
				new BigDecimal("1200"), NOW, BigDecimal.ONE, null, INDEX, null);

		assertThat(result.invested()).isEqualByComparingTo("2000");
		assertThat(result.mine()).isEqualByComparingTo("2700"); // 1,500 + 1,200
		assertThat(result.market()).isEqualByComparingTo("4125"); // 7.5 x 250 + 7.5 x 300
		assertThat(result.minePct()).isEqualByComparingTo("35");
		assertThat(result.marketPct()).isEqualByComparingTo("106.25");
	}

	@Test
	void anOpeningBalanceStartsAtItsMarketValueAndForeignMoneyUsesTheRateOfEachDay() {
		// The owner's average is irrelevant: 2 shares x 50 USD close x 1,300 = 130,000, which buys 1 index unit.
		Result result = MarketTwin.compare(List.of(trade(TransactionType.OPENING, D1, "2", "1", "1111")),
				new BigDecimal("280000"), NOW, new BigDecimal("1400"), closes(D1, "50"), INDEX, closes(D1, "1300"));

		assertThat(result.invested()).isEqualByComparingTo("130000");
		assertThat(result.market()).isEqualByComparingTo("420000"); // 1 x 300 x 1,400
	}

	@Test
	void givesNoAnswerWithoutTheNeededPrices() {
		List<LedgerTransaction> opening = List.of(trade(TransactionType.OPENING, D1, "2", "1", "1"));
		assertThat(MarketTwin.compare(opening, BigDecimal.TEN, NOW, BigDecimal.ONE, closes(D2, "5"), INDEX, null)).isNull();
		List<LedgerTransaction> early = List.of(trade(TransactionType.BUY, D1.minusDays(1), "1", "1", "1"));
		assertThat(MarketTwin.compare(early, BigDecimal.TEN, NOW, BigDecimal.ONE, null, INDEX, null)).isNull();
		List<LedgerTransaction> buy = List.of(trade(TransactionType.BUY, D1, "1", "1", "1"));
		assertThat(MarketTwin.compare(buy, BigDecimal.TEN, NOW.plusDays(11), BigDecimal.ONE, null, INDEX, null))
				.as("index price is too old").isNull();
	}

	private static LedgerTransaction trade(TransactionType type, LocalDate date, String quantity, String amount, String fx) {
		return LedgerTransaction.builder().accountId(1L).instrumentId(1L).type(type).tradeDate(date)
				.quantity(new BigDecimal(quantity)).price(BigDecimal.ONE).amount(new BigDecimal(amount))
				.fxRate(new BigDecimal(fx)).build();
	}

	private static NavigableMap<LocalDate, BigDecimal> closes(Object... dateAndPrice) {
		NavigableMap<LocalDate, BigDecimal> closes = new TreeMap<>();
		for (int i = 0; i < dateAndPrice.length; i += 2) {
			closes.put((LocalDate) dateAndPrice[i], new BigDecimal((String) dateAndPrice[i + 1]));
		}
		return closes;
	}
}
