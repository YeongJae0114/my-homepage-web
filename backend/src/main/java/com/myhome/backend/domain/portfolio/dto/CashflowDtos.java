package com.myhome.backend.domain.portfolio.dto;

import com.myhome.backend.domain.portfolio.entity.Account.AccountType;
import com.myhome.backend.domain.portfolio.entity.Account.IsaBenefitType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Dividend / interest cashflow and Korean ISA tax-benefit tracking DTOs. */
public final class CashflowDtos {

	private CashflowDtos() {
	}

	public record CashflowResponse(
			int year,
			List<Integer> availableYears,
			CashflowSummary summary,
			List<MonthlyCashflow> monthly,
			List<InstrumentCashflow> byInstrument,
			List<AccountCashflow> byAccount,
			IsaTaxSummary isa
	) {
	}

	public record CashflowSummary(
			BigDecimal yearTotalNetKrw,
			BigDecimal yearDividendKrw,
			BigDecimal yearInterestKrw,
			BigDecimal yearTotalTaxKrw,
			BigDecimal yearMonthlyAverageKrw,
			BigDecimal prevYearTotalNetKrw,
			BigDecimal yearOverYearPct,
			BigDecimal allTimeTotalNetKrw,
			int yearEventCount
	) {
	}

	public record MonthlyCashflow(
			int month,
			BigDecimal dividendKrw,
			BigDecimal interestKrw,
			BigDecimal taxKrw,
			BigDecimal totalNetKrw
	) {
	}

	public record InstrumentCashflow(
			Long instrumentId,
			String symbol,
			String name,
			BigDecimal totalNetKrw,
			BigDecimal totalTaxKrw,
			int paymentCount,
			BigDecimal weightPct
	) {
	}

	public record AccountCashflow(
			Long accountId,
			String accountName,
			AccountType accountType,
			BigDecimal dividendKrw,
			BigDecimal interestKrw,
			BigDecimal totalNetKrw
	) {
	}

	public record IsaTaxSummary(
			Long accountId,
			String accountName,
			IsaBenefitType benefitType,
			BigDecimal taxFreeLimitKrw,
			BigDecimal taxableDividendInterestKrw,
			BigDecimal taxableEtfRealizedKrw,
			BigDecimal netTaxableProfitKrw,
			BigDecimal remainingTaxFreeKrw,
			BigDecimal taxFreeUsedPct,
			BigDecimal estimatedTaxSavedKrw,
			BigDecimal annualContributionKrw,
			BigDecimal annualContributionLimitKrw,
			BigDecimal totalContributionKrw,
			BigDecimal totalContributionLimitKrw,
			LocalDate openedAt,
			LocalDate mandatoryMaturityDate,
			Long daysUntilMandatoryMaturity
	) {
	}
}
