package com.myhome.backend.domain.portfolio.service;

import static com.myhome.backend.domain.portfolio.dto.PortfolioNumbers.krw;
import static com.myhome.backend.domain.portfolio.dto.PortfolioNumbers.percent;

import com.myhome.backend.domain.portfolio.dto.CashflowDtos.AccountCashflow;
import com.myhome.backend.domain.portfolio.dto.CashflowDtos.CashflowResponse;
import com.myhome.backend.domain.portfolio.dto.CashflowDtos.CashflowSummary;
import com.myhome.backend.domain.portfolio.dto.CashflowDtos.InstrumentCashflow;
import com.myhome.backend.domain.portfolio.dto.CashflowDtos.IsaTaxSummary;
import com.myhome.backend.domain.portfolio.dto.CashflowDtos.MonthlyCashflow;
import com.myhome.backend.domain.portfolio.entity.Account;
import com.myhome.backend.domain.portfolio.entity.Account.AccountType;
import com.myhome.backend.domain.portfolio.entity.Account.IsaBenefitType;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.TaxType;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction.TransactionType;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.Inputs;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Pure calculator for annual/monthly dividend & interest cashflows and Korean brokerage ISA tax-benefit tracking.
 *
 * <p>Korean brokerage ISA rules modeled:
 * <ul>
 *   <li>Domestic stocks ({@code DOMESTIC_STOCK}) & domestic equity ETFs ({@code DOMESTIC_EQUITY_ETF}) capital gains are non-taxable and excluded from ISA net taxable profit.</li>
 *   <li>Dividends, interest, and realized profit/loss from other ETFs ({@code OTHER_ETF}) & foreign securities are netted together (손익통산).</li>
 *   <li>Net taxable profit up to 2,000,000 KRW (GENERAL) or 4,000,000 KRW (LOW_INCOME) is tax-free; excess is taxed at 9.9% vs 15.4% in a regular account.</li>
 *   <li>Annual contribution cap: 20,000,000 KRW; cumulative cap: 100,000,000 KRW; mandatory holding period: 3 years from {@code openedAt}.</li>
 * </ul>
 */
public final class PortfolioCashflowCalculator {

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
	private static final BigDecimal REGULAR_TAX_RATE = new BigDecimal("0.154");
	private static final BigDecimal ISA_EXCESS_TAX_RATE = new BigDecimal("0.099");
	private static final BigDecimal ISA_LIMIT_GENERAL = new BigDecimal("2000000");
	private static final BigDecimal ISA_LIMIT_LOW_INCOME = new BigDecimal("4000000");
	private static final BigDecimal ISA_ANNUAL_CONTRIBUTION_LIMIT = new BigDecimal("20000000");
	private static final BigDecimal ISA_TOTAL_CONTRIBUTION_LIMIT = new BigDecimal("100000000");

	private PortfolioCashflowCalculator() {
	}

	public static CashflowResponse compute(Inputs inputs, LocalDate today, Integer requestedYear) {
		int year = requestedYear == null ? today.getYear() : requestedYear;

		TreeSet<Integer> yearSet = new TreeSet<>(Comparator.reverseOrder());
		yearSet.add(today.getYear());
		yearSet.add(year);

		Map<Long, Account> accountMap = inputs.accounts().stream()
				.collect(Collectors.toMap(Account::getId, a -> a, (a, b) -> a, LinkedHashMap::new));

		BigDecimal[] monthDiv = new BigDecimal[13];
		BigDecimal[] monthInt = new BigDecimal[13];
		BigDecimal[] monthTax = new BigDecimal[13];
		for (int m = 1; m <= 12; m++) {
			monthDiv[m] = BigDecimal.ZERO;
			monthInt[m] = BigDecimal.ZERO;
			monthTax[m] = BigDecimal.ZERO;
		}

		BigDecimal yearDiv = BigDecimal.ZERO;
		BigDecimal yearInt = BigDecimal.ZERO;
		BigDecimal yearTax = BigDecimal.ZERO;
		BigDecimal prevYearNet = BigDecimal.ZERO;
		BigDecimal allTimeNet = BigDecimal.ZERO;
		int yearEventCount = 0;

		Map<Long, BigDecimal> instNet = new HashMap<>();
		Map<Long, BigDecimal> instTax = new HashMap<>();
		Map<Long, Integer> instCount = new HashMap<>();

		Map<Long, BigDecimal> accDiv = new HashMap<>();
		Map<Long, BigDecimal> accInt = new HashMap<>();

		for (LedgerTransaction tx : inputs.transactions()) {
			if (tx.getType() != TransactionType.DIVIDEND && tx.getType() != TransactionType.INTEREST) {
				continue;
			}
			int txYear = tx.getTradeDate().getYear();
			yearSet.add(txYear);

			BigDecimal amt = tx.getAmount();
			BigDecimal tax = tx.getTax() == null ? BigDecimal.ZERO : tx.getTax();
			allTimeNet = allTimeNet.add(amt);

			if (txYear == year - 1) {
				prevYearNet = prevYearNet.add(amt);
			}
			if (txYear != year) {
				continue;
			}

			int month = tx.getTradeDate().getMonthValue();
			yearEventCount++;
			yearTax = yearTax.add(tax);
			monthTax[month] = monthTax[month].add(tax);

			if (tx.getType() == TransactionType.DIVIDEND) {
				yearDiv = yearDiv.add(amt);
				monthDiv[month] = monthDiv[month].add(amt);
				accDiv.merge(tx.getAccountId(), amt, BigDecimal::add);
				if (tx.getInstrumentId() != null) {
					instNet.merge(tx.getInstrumentId(), amt, BigDecimal::add);
					instTax.merge(tx.getInstrumentId(), tax, BigDecimal::add);
					instCount.merge(tx.getInstrumentId(), 1, Integer::sum);
				}
			} else {
				yearInt = yearInt.add(amt);
				monthInt[month] = monthInt[month].add(amt);
				accInt.merge(tx.getAccountId(), amt, BigDecimal::add);
			}
		}

		BigDecimal yearTotalNet = yearDiv.add(yearInt);
		int divisorMonths = year == today.getYear() ? Math.max(1, today.getMonthValue()) : 12;
		BigDecimal monthlyAvg = yearTotalNet.divide(BigDecimal.valueOf(divisorMonths), 2, RoundingMode.HALF_UP);
		BigDecimal yoyPct = prevYearNet.signum() > 0
				? percent(yearTotalNet.subtract(prevYearNet).multiply(HUNDRED)
						.divide(prevYearNet, 8, RoundingMode.HALF_UP))
				: null;

		CashflowSummary summary = new CashflowSummary(
				krw(yearTotalNet),
				krw(yearDiv),
				krw(yearInt),
				krw(yearTax),
				krw(monthlyAvg),
				krw(prevYearNet),
				yoyPct,
				krw(allTimeNet),
				yearEventCount);

		List<MonthlyCashflow> monthly = new ArrayList<>(12);
		for (int m = 1; m <= 12; m++) {
			monthly.add(new MonthlyCashflow(
					m,
					krw(monthDiv[m]),
					krw(monthInt[m]),
					krw(monthTax[m]),
					krw(monthDiv[m].add(monthInt[m]))));
		}

		List<InstrumentCashflow> byInstrument = new ArrayList<>();
		for (Map.Entry<Long, BigDecimal> entry : instNet.entrySet()) {
			Instrument inst = inputs.instruments().get(entry.getKey());
			if (inst == null) {
				continue;
			}
			BigDecimal net = entry.getValue();
			BigDecimal weight = yearDiv.signum() > 0
					? percent(net.multiply(HUNDRED).divide(yearDiv, 8, RoundingMode.HALF_UP))
					: null;
			byInstrument.add(new InstrumentCashflow(
					inst.getId(),
					inst.getSymbol(),
					inst.getName(),
					krw(net),
					krw(instTax.getOrDefault(inst.getId(), BigDecimal.ZERO)),
					instCount.getOrDefault(inst.getId(), 0),
					weight));
		}
		byInstrument.sort(Comparator.comparing(InstrumentCashflow::totalNetKrw).reversed());

		List<AccountCashflow> byAccount = new ArrayList<>();
		for (Account acc : inputs.accounts()) {
			BigDecimal d = accDiv.getOrDefault(acc.getId(), BigDecimal.ZERO);
			BigDecimal i = accInt.getOrDefault(acc.getId(), BigDecimal.ZERO);
			BigDecimal tot = d.add(i);
			if (tot.signum() == 0) {
				continue;
			}
			byAccount.add(new AccountCashflow(
					acc.getId(),
					acc.getName(),
					acc.getAccountType(),
					krw(d),
					krw(i),
					krw(tot)));
		}
		byAccount.sort(Comparator.comparing(AccountCashflow::totalNetKrw).reversed());

		IsaTaxSummary isa = computeIsaSummary(inputs, accountMap, today, year);

		return new CashflowResponse(
				year,
				List.copyOf(yearSet),
				summary,
				monthly,
				byInstrument,
				byAccount,
				isa);
	}

	private static IsaTaxSummary computeIsaSummary(
			Inputs inputs, Map<Long, Account> accountMap, LocalDate today, int year) {
		Account isaAccount = inputs.accounts().stream()
				.filter(acc -> acc.getAccountType() == AccountType.ISA && acc.getClosedAt() == null)
				.findFirst()
				.orElse(null);
		if (isaAccount == null) {
			return null;
		}

		Long isaId = isaAccount.getId();
		IsaBenefitType benefitType = isaAccount.getIsaBenefitType() == null
				? IsaBenefitType.GENERAL
				: isaAccount.getIsaBenefitType();
		BigDecimal taxFreeLimit = benefitType == IsaBenefitType.LOW_INCOME
				? ISA_LIMIT_LOW_INCOME
				: ISA_LIMIT_GENERAL;

		Map<UUID, List<LedgerTransaction>> transferLegs = inputs.transactions().stream()
				.filter(tx -> tx.getTransferGroupId() != null)
				.collect(Collectors.groupingBy(LedgerTransaction::getTransferGroupId));
		Set<Long> allAccountIds = accountMap.keySet();

		BigDecimal taxableDivInt = BigDecimal.ZERO;
		BigDecimal taxableEtfRealized = BigDecimal.ZERO;
		BigDecimal annualContrib = BigDecimal.ZERO;
		BigDecimal totalContrib = BigDecimal.ZERO;

		// Track moving-average cost per instrument inside the ISA account for exact OTHER_ETF realized P&L.
		Map<Long, BigDecimal> qtyByInst = new HashMap<>();
		Map<Long, BigDecimal> costKrwByInst = new HashMap<>();

		for (LedgerTransaction tx : inputs.transactions()) {
			if (!isaId.equals(tx.getAccountId())) {
				continue;
			}
			BigDecimal amt = tx.getAmount();
			BigDecimal fee = tx.getFee() == null ? BigDecimal.ZERO : tx.getFee();
			BigDecimal tax = tx.getTax() == null ? BigDecimal.ZERO : tx.getTax();
			boolean inYear = tx.getTradeDate().getYear() == year;

			switch (tx.getType()) {
				case OPENING -> {
					totalContrib = totalContrib.add(amt);
					if (tx.getInstrumentId() != null && tx.getQuantity() != null && tx.getQuantity().signum() > 0) {
						qtyByInst.merge(tx.getInstrumentId(), tx.getQuantity(), BigDecimal::add);
						costKrwByInst.merge(tx.getInstrumentId(), amt, BigDecimal::add);
					}
				}
				case DEPOSIT -> {
					totalContrib = totalContrib.add(amt);
					if (inYear) {
						annualContrib = annualContrib.add(amt);
					}
				}
				case WITHDRAW -> {
					totalContrib = totalContrib.subtract(amt);
					if (inYear) {
						annualContrib = annualContrib.subtract(amt);
					}
				}
				case TRANSFER_IN -> {
					if (isExternalTransfer(tx, transferLegs, allAccountIds)) {
						totalContrib = totalContrib.add(amt);
						if (inYear) {
							annualContrib = annualContrib.add(amt);
						}
					}
				}
				case TRANSFER_OUT -> {
					if (isExternalTransfer(tx, transferLegs, allAccountIds)) {
						totalContrib = totalContrib.subtract(amt);
						if (inYear) {
							annualContrib = annualContrib.subtract(amt);
						}
					}
				}
				case DIVIDEND, INTEREST -> {
					// Pre-tax distribution/interest counts toward ISA net taxable income.
					taxableDivInt = taxableDivInt.add(amt).add(tax);
				}
				case BUY -> {
					if (tx.getInstrumentId() != null && tx.getQuantity() != null && tx.getQuantity().signum() > 0) {
						qtyByInst.merge(tx.getInstrumentId(), tx.getQuantity(), BigDecimal::add);
						costKrwByInst.merge(tx.getInstrumentId(), amt.add(fee), BigDecimal::add);
					}
				}
				case SELL -> {
					if (tx.getInstrumentId() != null && tx.getQuantity() != null && tx.getQuantity().signum() > 0) {
						Long instId = tx.getInstrumentId();
						BigDecimal prevQty = qtyByInst.getOrDefault(instId, BigDecimal.ZERO);
						BigDecimal prevCost = costKrwByInst.getOrDefault(instId, BigDecimal.ZERO);
						BigDecimal sellQty = tx.getQuantity();
						BigDecimal costBasis = prevQty.signum() > 0
								? prevCost.multiply(sellQty).divide(prevQty, 8, RoundingMode.HALF_UP)
								: BigDecimal.ZERO;
						BigDecimal proceeds = amt.subtract(fee).subtract(tax);
						BigDecimal realized = proceeds.subtract(costBasis);

						BigDecimal remainQty = prevQty.subtract(sellQty).max(BigDecimal.ZERO);
						BigDecimal remainCost = remainQty.signum() == 0
								? BigDecimal.ZERO
								: prevCost.subtract(costBasis).max(BigDecimal.ZERO);
						qtyByInst.put(instId, remainQty);
						costKrwByInst.put(instId, remainCost);

						Instrument inst = inputs.instruments().get(instId);
						if (inst != null && isIsaTaxableCapitalGain(inst.getTaxType())) {
							taxableEtfRealized = taxableEtfRealized.add(realized);
						}
					}
				}
				default -> {
					// FEE, TAX, LOAN_* not counted toward ISA taxable profit
				}
			}
		}

		BigDecimal netTaxableProfit = taxableDivInt.add(taxableEtfRealized).max(BigDecimal.ZERO);
		BigDecimal remainingTaxFree = taxFreeLimit.subtract(netTaxableProfit).max(BigDecimal.ZERO);
		BigDecimal taxFreeUsedPct = percent(netTaxableProfit.min(taxFreeLimit).multiply(HUNDRED)
				.divide(taxFreeLimit, 8, RoundingMode.HALF_UP));

		BigDecimal regularTax = netTaxableProfit.multiply(REGULAR_TAX_RATE);
		BigDecimal isaTax = netTaxableProfit.subtract(taxFreeLimit).max(BigDecimal.ZERO).multiply(ISA_EXCESS_TAX_RATE);
		BigDecimal estimatedTaxSaved = regularTax.subtract(isaTax).max(BigDecimal.ZERO);

		LocalDate openedAt = isaAccount.getOpenedAt();
		LocalDate mandatoryMaturity = openedAt == null ? null : openedAt.plusYears(3);
		Long daysUntilMaturity = mandatoryMaturity == null ? null : ChronoUnit.DAYS.between(today, mandatoryMaturity);

		return new IsaTaxSummary(
				isaAccount.getId(),
				isaAccount.getName(),
				benefitType,
				krw(taxFreeLimit),
				krw(taxableDivInt),
				krw(taxableEtfRealized),
				krw(netTaxableProfit),
				krw(remainingTaxFree),
				taxFreeUsedPct,
				krw(estimatedTaxSaved),
				krw(annualContrib.max(BigDecimal.ZERO)),
				krw(ISA_ANNUAL_CONTRIBUTION_LIMIT),
				krw(totalContrib.max(BigDecimal.ZERO)),
				krw(ISA_TOTAL_CONTRIBUTION_LIMIT),
				openedAt,
				mandatoryMaturity,
				daysUntilMaturity);
	}

	private static boolean isIsaTaxableCapitalGain(TaxType taxType) {
		return taxType == TaxType.OTHER_ETF || taxType == TaxType.FOREIGN_STOCK;
	}

	private static boolean isExternalTransfer(
			LedgerTransaction leg, Map<UUID, List<LedgerTransaction>> transferLegs, Set<Long> allAccountIds) {
		if (leg.getTransferGroupId() == null) {
			return true;
		}
		return transferLegs.getOrDefault(leg.getTransferGroupId(), List.of()).stream()
				.filter(other -> !other.getId().equals(leg.getId()))
				.noneMatch(other -> allAccountIds.contains(other.getAccountId()));
	}
}
