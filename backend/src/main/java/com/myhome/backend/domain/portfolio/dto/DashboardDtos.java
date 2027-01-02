package com.myhome.backend.domain.portfolio.dto;

import com.myhome.backend.domain.portfolio.entity.Account.AccountType;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.Instrument.Region;
import com.myhome.backend.domain.portfolio.entity.MarketDataSource;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.AssetGroup;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/** One response for the whole owner dashboard. KRW amounts are whole won, rates are percent with 2 decimals. */
public final class DashboardDtos {

	private DashboardDtos() {
	}

	public record DashboardResponse(
			Summary summary,
			Performance performance,
			PeriodAttribution attribution,
			List<Allocation> allocation,
			Exposure exposure,
			List<HistoryPoint> history,
			List<Holding> holdings,
			List<AccountSummary> accounts,
			List<Maturity> upcomingMaturities,
			List<SoldStock> soldStocks,
			List<CashBalance> cash,
			Freshness freshness,
			OffsetDateTime calculatedAt
	) {
	}

	/**
	 * Period-based (1D/1W/1M/1Y) net-worth attribution with dual-baseline clamping and historical period navigation.
	 * cashFxGain is the part of marketGain that came from holding or exchanging dollars.
	 * sessionNotice is set while a new month or year has had no market day yet: the finished one is shown until then.
	 */
	public record PeriodAttribution(
			String period,
			String periodLabel,
			LocalDate baseDate,
			LocalDate asOfDate,
			LocalDate trackingStartDate,
			boolean clampedToTrackingStart,
			boolean currentPeriod,
			LocalDate prevAsOf,
			LocalDate nextAsOf,
			BigDecimal baseNetWorth,
			BigDecimal endNetWorth,
			BigDecimal netWorthChange,
			BigDecimal netContribution,
			BigDecimal marketGain,
			BigDecimal incomeGain,
			BigDecimal investmentGain,
			BigDecimal boughtAmount,
			BigDecimal soldAmount,
			BigDecimal cashFxGain,
			BigDecimal returnRate,
			List<HoldingContribution> holdings,
			List<AccountContribution> accounts,
			String sessionNotice
	) {
	}

	/**
	 * A priceDate on or before the base date means no market day inside the window. For 1D, lastSession* then hold the
	 * change of the stock's own last market day, which is not part of the totals.
	 */
	public record HoldingContribution(
			Long instrumentId,
			String symbol,
			String name,
			BigDecimal quantity,
			int accountCount,
			BigDecimal startValueKrw,
			BigDecimal endValueKrw,
			BigDecimal contributionKrw,
			BigDecimal returnRate,
			LocalDate priceDate,
			BigDecimal lastSessionKrw,
			BigDecimal lastSessionRate
	) {
		public HoldingContribution withLastSession(HoldingContribution session) {
			return new HoldingContribution(instrumentId, symbol, name, quantity, accountCount, startValueKrw, endValueKrw,
					contributionKrw, returnRate, priceDate, session.contributionKrw, session.returnRate);
		}
	}

	public record AccountContribution(
			Long accountId,
			String accountName,
			AccountType accountType,
			BigDecimal startValueKrw,
			BigDecimal endValueKrw,
			BigDecimal netFlowKrw,
			BigDecimal investmentGainKrw,
			BigDecimal incomeGainKrw,
			BigDecimal returnRate
	) {
	}

	/** Month-over-month compares with the last snapshot of the previous month; null without one. */
	public record Summary(
			BigDecimal totalAssets,
			BigDecimal totalLiabilities,
			BigDecimal netWorth,
			BigDecimal monthOverMonthChange,
			BigDecimal monthOverMonthRate,
			PeriodChange dayChange,
			PeriodChange monthChange
	) {
	}

	/** Investment changes exclude contributions using frozen scope_cumulative_flow, including late entries. */
	public record PeriodChange(LocalDate baseDate, BigDecimal netWorthChange,
			BigDecimal investmentChange, BigDecimal netContribution, BigDecimal investmentGain) {
	}

	/** XIRR since the first contribution (not annualized under a year); TWR since the first snapshot. */
	public record Performance(
			BigDecimal xirr,
			Boolean xirrAnnualized,
			LocalDate since,
			BigDecimal twr,
			LocalDate twrSince,
			BigDecimal unrealizedProfit,
			BigDecimal realizedProfit,
			BigDecimal dividendIncome,
			BigDecimal netContribution
	) {
	}

	/** Every stock with a sale, all accounts together; quantity is what is still held. */
	public record SoldStock(Long instrumentId, String symbol, String name, LocalDate lastSoldOn, BigDecimal quantity,
			BigDecimal realizedProfit, BigDecimal dividends) {
	}

	/** usdKrw is usd at the latest rate. */
	public record CashBalance(Long accountId, String accountName, BigDecimal krw, BigDecimal usd, BigDecimal usdKrw) {
	}

	public record Allocation(AssetGroup group, BigDecimal amount, BigDecimal weightPercent) {
	}

	public record Exposure(List<ExposureItem> byRegion, List<ExposureItem> byCurrency, List<ExposureItem> byAssetClass) {
	}

	public record ExposureItem(String key, BigDecimal amount, BigDecimal weightPercent) {
	}

	public record HistoryPoint(LocalDate date, BigDecimal totalAssets, BigDecimal totalLiabilities, BigDecimal netWorth) {
	}

	/** priceEffect / fxEffect only for foreign-currency holdings; priceDate null means valued at average cost. */
	public record Holding(
			Long instrumentId,
			String symbol,
			String name,
			Market market,
			String tradingCurrency,
			Region exposureRegion,
			boolean fxHedged,
			Long accountId,
			String accountName,
			BigDecimal quantity,
			BigDecimal avgPriceLocal,
			BigDecimal closePrice,
			LocalDate priceDate,
			boolean priceStale,
			MarketDataSource priceSource,
			OffsetDateTime priceCollectedAt,
			BigDecimal marketValueKrw,
			BigDecimal costKrw,
			BigDecimal unrealizedProfit,
			BigDecimal returnRate,
			BigDecimal priceEffect,
			BigDecimal fxEffect,
			BigDecimal weightPercent,
			BigDecimal periodChangeKrw,
			BigDecimal periodReturnRate,
			DayChange dayChange
	) {
	}

	/**
	 * Names the market day behind a 1D change (오늘, 어제, 어젯밤, 1/1 장). When another market has already moved on to
	 * a newer day, periodChangeKrw no longer covers this stock's last session: lastSessionKrw then holds that session
	 * and sinceLabel names what periodChangeKrw is left with.
	 */
	public record DayChange(String label, BigDecimal lastSessionKrw, BigDecimal lastSessionRate, String sinceLabel) {
	}

	/** valueKrw is the outstanding balance for loans (group LIABILITY). */
	public record AccountSummary(
			Long id,
			String name,
			String institution,
			AccountType accountType,
			AssetGroup group,
			BigDecimal valueKrw
	) {
	}

	/** expectedInterestAfterTax: estimate (15.4% withholding), null when rate or dates are missing. */
	public record Maturity(
			Long accountId,
			String name,
			AccountType accountType,
			LocalDate maturityDate,
			long daysLeft,
			BigDecimal expectedInterestAfterTax
	) {
	}

	public record Freshness(
			LocalDate oldestPriceDate,
			LocalDate latestPriceDate,
			int staleHoldings,
			OffsetDateTime latestCollectedAt,
			List<FxQuote> fxRates
	) {
	}

	public record FxQuote(String currency, BigDecimal rateToKrw, LocalDate rateDate) {
	}
}
