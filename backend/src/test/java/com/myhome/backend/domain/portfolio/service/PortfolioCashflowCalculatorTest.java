package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhome.backend.domain.portfolio.dto.CashflowDtos.CashflowResponse;
import com.myhome.backend.domain.portfolio.entity.Account;
import com.myhome.backend.domain.portfolio.entity.Account.AccountType;
import com.myhome.backend.domain.portfolio.entity.Account.IsaBenefitType;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.AssetClass;
import com.myhome.backend.domain.portfolio.entity.Instrument.InstrumentType;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.Instrument.PriceSource;
import com.myhome.backend.domain.portfolio.entity.Instrument.Region;
import com.myhome.backend.domain.portfolio.entity.Instrument.TaxType;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction.TransactionType;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.Inputs;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PortfolioCashflowCalculatorTest {

	@Test
	void computesMonthlyCashflowsAndIsaTaxLossOffsettingAccurately() {
		Account isa = Account.builder()
				.name("IBK ISA")
				.institution("IBK투자증권")
				.accountType(AccountType.ISA)
				.isaBenefitType(IsaBenefitType.GENERAL)
				.openedAt(LocalDate.of(2025, 1, 10))
				.build();
		ReflectionTestUtils.setField(isa, "id", 1L);

		Instrument sp500 = instrument(10L, "360750", "TIGER 미국S&P500", TaxType.OTHER_ETF);
		Instrument hyundai = instrument(11L, "005380", "현대차", TaxType.DOMESTIC_STOCK);

		List<LedgerTransaction> txs = List.of(
				// Historical opening balance (counts in total ISA principal, NOT annual 2026 deposit cap)
				tx(1L, 1L, TransactionType.OPENING, LocalDate.of(2026, 1, 5), 10L, "100", "20000", "2000000", "0"),
				tx(2L, 1L, TransactionType.OPENING, LocalDate.of(2026, 1, 5), 11L, "10", "250000", "2500000", "0"),
				// 2026 cash deposit -> counts in both annual & total contribution
				tx(3L, 1L, TransactionType.DEPOSIT, LocalDate.of(2026, 2, 1), null, null, null, "3000000", "0"),
				// Dividends in 2026 (March & June)
				tx(4L, 1L, TransactionType.DIVIDEND, LocalDate.of(2026, 3, 15), 10L, null, null, "1500000", "0"),
				tx(5L, 1L, TransactionType.DIVIDEND, LocalDate.of(2026, 6, 20), 11L, null, null, "1000000", "0"),
				// Sell OTHER_ETF at profit (+500,000) -> counts toward ISA taxable net profit
				tx(6L, 1L, TransactionType.SELL, LocalDate.of(2026, 7, 10), 10L, "50", "30000", "1500000", "0"),
				// Sell DOMESTIC_STOCK at profit (+500,000) -> non-taxable in Korea, excluded from ISA net taxable profit
				tx(7L, 1L, TransactionType.SELL, LocalDate.of(2026, 8, 10), 11L, "5", "350000", "1750000", "0")
		);

		Inputs inputs = new Inputs(
				List.of(isa),
				Map.of(10L, sp500, 11L, hyundai),
				txs,
				Map.of(),
				Map.of(),
				Map.of());

		CashflowResponse res = PortfolioCashflowCalculator.compute(inputs, LocalDate.of(2026, 12, 17), 2026);

		// Dividend summary
		assertThat(res.summary().yearTotalNetKrw()).isEqualByComparingTo("2500000");
		assertThat(res.summary().yearEventCount()).isEqualTo(2);
		assertThat(res.monthly().get(2).totalNetKrw()).isEqualByComparingTo("1500000"); // March
		assertThat(res.monthly().get(5).totalNetKrw()).isEqualByComparingTo("1000000"); // June
		assertThat(res.byInstrument()).hasSize(2);

		// ISA tax calculation:
		// Dividends (2,500,000) + OTHER_ETF realized (+500,000) = 3,000,000 (DOMESTIC_STOCK +500,000 excluded!)
		// General limit = 2,000,000 -> remaining 0
		// Regular tax (15.4% * 3,000,000) = 462,000
		// ISA tax (9.9% * 1,000,000 excess) = 99,000 -> Saved = 363,000
		assertThat(res.isa()).isNotNull();
		assertThat(res.isa().taxFreeLimitKrw()).isEqualByComparingTo("2000000");
		assertThat(res.isa().taxableDividendInterestKrw()).isEqualByComparingTo("2500000");
		assertThat(res.isa().taxableEtfRealizedKrw()).isEqualByComparingTo("500000");
		assertThat(res.isa().netTaxableProfitKrw()).isEqualByComparingTo("3000000");
		assertThat(res.isa().remainingTaxFreeKrw()).isEqualByComparingTo("0");
		assertThat(res.isa().estimatedTaxSavedKrw()).isEqualByComparingTo("363000");
		assertThat(res.isa().annualContributionKrw()).isEqualByComparingTo("3000000");
		assertThat(res.isa().totalContributionKrw()).isEqualByComparingTo("7500000");
		assertThat(res.isa().mandatoryMaturityDate()).isEqualTo(LocalDate.of(2028, 1, 10));
	}

	@Test
	void takesFeesFromTheIsaProfitOnce() {
		Account isa = Account.builder().name("ISA").institution("test").accountType(AccountType.ISA).build();
		ReflectionTestUtils.setField(isa, "id", 1L);
		LocalDate day = LocalDate.of(2026, 12, 28);
		// 1,000,000 + 1,000 fee in, 1,100,000 - 1,000 fee out: the settled amounts already say so.
		List<LedgerTransaction> txs = List.of(
				LedgerTransaction.builder().id(1L).accountId(1L).type(TransactionType.BUY).tradeDate(day).instrumentId(10L)
						.quantity(BigDecimal.TEN).price(new BigDecimal("100000")).amount(new BigDecimal("1001000")).fee(new BigDecimal("1000")).build(),
				LedgerTransaction.builder().id(2L).accountId(1L).type(TransactionType.SELL).tradeDate(day).instrumentId(10L)
						.quantity(BigDecimal.TEN).price(new BigDecimal("110000")).amount(new BigDecimal("1099000")).fee(new BigDecimal("1000")).build());
		Inputs inputs = new Inputs(List.of(isa), Map.of(10L, instrument(10L, "360750", "ETF", TaxType.OTHER_ETF)), txs,
				Map.of(), Map.of(), Map.of());

		assertThat(PortfolioCashflowCalculator.compute(inputs, day, 2026).isa().taxableEtfRealizedKrw()).isEqualByComparingTo("98000");
	}

	private static Instrument instrument(Long id, String symbol, String name, TaxType taxType) {
		Instrument inst = Instrument.builder()
				.symbol(symbol)
				.name(name)
				.market(Market.KRX)
				.tradingCurrency("KRW")
				.instrumentType(taxType == TaxType.DOMESTIC_STOCK ? InstrumentType.STOCK : InstrumentType.ETF)
				.underlyingAssetClass(AssetClass.EQUITY)
				.exposureRegion(taxType == TaxType.OTHER_ETF ? Region.US : Region.KR)
				.fxHedged(false)
				.taxType(taxType)
				.priceSource(PriceSource.KIS)
				.active(true)
				.build();
		ReflectionTestUtils.setField(inst, "id", id);
		return inst;
	}

	private static LedgerTransaction tx(
			Long id, Long accountId, TransactionType type, LocalDate date, Long instrumentId,
			String qty, String price, String amount, String tax) {
		return LedgerTransaction.builder()
				.id(id)
				.accountId(accountId)
				.type(type)
				.tradeDate(date)
				.instrumentId(instrumentId)
				.quantity(qty == null ? null : new BigDecimal(qty))
				.price(price == null ? null : new BigDecimal(price))
				.fxRate(BigDecimal.ONE)
				.amount(new BigDecimal(amount))
				.fee(BigDecimal.ZERO)
				.tax(new BigDecimal(tax))
				.build();
	}
}
