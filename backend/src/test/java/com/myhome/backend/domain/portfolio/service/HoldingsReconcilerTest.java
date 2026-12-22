package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.Change;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.PreviewLine;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ScreenHolding;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction.TransactionType;
import com.myhome.backend.domain.portfolio.service.HoldingsCalculator.Position;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class HoldingsReconcilerTest {

	private static final BigDecimal KRW = BigDecimal.ONE;

	@Test
	void derivesBuyPriceFromTheAverageChange() {
		// 10 @ 10,000 -> 15 @ 11,000: the 5 new shares cost 65,000.
		PreviewLine line = HoldingsReconciler.compare(screen("15", "11000", "12500"), held("10", "100000"), null, KRW, false);

		assertThat(line.change()).isEqualTo(Change.INCREASED);
		assertThat(line.type()).isEqualTo(TransactionType.BUY);
		assertThat(line.quantity()).isEqualByComparingTo("5");
		assertThat(line.price()).isEqualByComparingTo("13000");
	}

	@Test
	void fallsBackToMarketPriceWhenDerivedPriceIsImpossible() {
		// Average fell so far that the new shares would have a negative price.
		PreviewLine line = HoldingsReconciler.compare(screen("11", "5000", null), held("10", "100000"), new BigDecimal("9000"), KRW, false);

		assertThat(line.price()).isEqualByComparingTo("9000");
		assertThat(line.note()).contains("계산할 수 없어 현재가");
	}

	@Test
	void sellsTheDifferenceAndTreatsNewHoldingsByAccountHistory() {
		PreviewLine sold = HoldingsReconciler.compare(screen("4", "10000", "12000"), held("10", "100000"), null, KRW, false);
		assertThat(sold.type()).isEqualTo(TransactionType.SELL);
		assertThat(sold.quantity()).isEqualByComparingTo("6");
		assertThat(sold.price()).isEqualByComparingTo("12000");

		assertThat(HoldingsReconciler.compare(screen("4", "10000", null), null, null, KRW, true).type())
				.isEqualTo(TransactionType.OPENING);
		assertThat(HoldingsReconciler.compare(screen("4", "10000", null), null, null, KRW, false).type())
				.isEqualTo(TransactionType.BUY);
	}

	@Test
	void sameQuantityCreatesNoEntryButReportsDifferentAverage() {
		PreviewLine same = HoldingsReconciler.compare(screen("10", "10001", null), held("10", "100000"), null, KRW, false);
		assertThat(same.change()).isEqualTo(Change.SAME);
		assertThat(same.type()).isNull();
		assertThat(same.note()).isNull();

		assertThat(HoldingsReconciler.compare(screen("10", "12000", null), held("10", "100000"), null, KRW, false).note())
				.contains("평단이 다릅니다", "10000");
	}

	private static ScreenHolding screen(String quantity, String average, String current) {
		return new ScreenHolding(1L, new BigDecimal(quantity), new BigDecimal(average),
				current == null ? null : new BigDecimal(current));
	}

	private static Position held(String quantity, String cost) {
		return new Position(1L, 1L, new BigDecimal(quantity), new BigDecimal(cost), new BigDecimal(cost),
				BigDecimal.ZERO, BigDecimal.ZERO);
	}
}
