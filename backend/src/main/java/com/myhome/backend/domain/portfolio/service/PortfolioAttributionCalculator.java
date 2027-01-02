package com.myhome.backend.domain.portfolio.service;

import static com.myhome.backend.domain.portfolio.dto.PortfolioNumbers.krw;
import static com.myhome.backend.domain.portfolio.dto.PortfolioNumbers.percent;
import static com.myhome.backend.domain.portfolio.dto.PortfolioNumbers.plain;

import com.myhome.backend.domain.portfolio.dto.DashboardDtos.AccountContribution;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.DayChange;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.HoldingContribution;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.PeriodAttribution;
import com.myhome.backend.domain.portfolio.entity.Account;
import com.myhome.backend.domain.portfolio.entity.Account.AccountType;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction.TransactionType;
import com.myhome.backend.domain.portfolio.entity.Price;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.HoldingValue;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.Inputs;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.Result;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZonedDateTime;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Computes period-based (1D / 1W / 1M / 1Y) net-worth attribution:
 * - Dual-baseline clamping: clamps requested baseDate to trackingStartDate (first OPENING/tx date) so
 *   initial historical cost bases never pollute period deposits or period investment losses.
 * - 3-component decomposition: netWorthChange == netContribution + marketGain + incomeGain.
 * - Consolidated per-instrument contribution (combining holdings across ISA / DC / brokerage accounts).
 * - Per-account contribution and per-(account, instrument) holding period deltas.
 */
public final class PortfolioAttributionCalculator {

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
	private static final BigDecimal HALF = new BigDecimal("0.5");

	public enum AttributionPeriod {
		D1("1D"), W1("1W"), M1("1M"), Y1("1Y");

		private final String code;

		AttributionPeriod(String code) {
			this.code = code;
		}

		public String code() {
			return code;
		}

		public static AttributionPeriod fromParam(String raw) {
			if (raw == null || raw.isBlank()) {
				return D1;
			}
			return switch (raw.trim().toUpperCase(Locale.ROOT)) {
				case "1W", "W1", "WEEK" -> W1;
				case "1M", "M1", "MONTH" -> M1;
				case "1Y", "Y1", "YEAR" -> Y1;
				default -> D1;
			};
		}
	}

	public record HoldingPeriodDelta(BigDecimal changeKrw, BigDecimal returnRatePct) {
	}

	public record AttributionComputation(
			PeriodAttribution attribution,
			Map<AccountInstrumentKey, HoldingPeriodDelta> holdingDeltas
	) {
	}

	public record AccountInstrumentKey(Long accountId, Long instrumentId) {
	}

	private PortfolioAttributionCalculator() {
	}

	public static AttributionComputation compute(
			Inputs inputs, Result todayResult, LocalDate today, AttributionPeriod period) {
		return compute(inputs, todayResult, today, period, null);
	}

	public static AttributionComputation compute(
			Inputs inputs, Result todayResult, LocalDate today, AttributionPeriod period, LocalDate requestedAsOf) {
		AttributionComputation window = computeWindow(inputs, todayResult, today, period, requestedAsOf);
		return period == AttributionPeriod.D1 ? withLastSessions(inputs, todayResult, today, window) : window;
	}

	/** One base date serves every stock, so a market that was closed since then gets its own last day beside the totals. */
	private static AttributionComputation withLastSessions(
			Inputs inputs, Result todayResult, LocalDate today, AttributionComputation window) {
		PeriodAttribution day = window.attribution();
		Map<LocalDate, Map<Long, HoldingContribution>> sessions = new HashMap<>();
		List<HoldingContribution> holdings = day.holdings().stream().map(holding -> {
			if (holding.priceDate() == null || holding.priceDate().isAfter(day.baseDate())) {
				return holding;
			}
			HoldingContribution session = sessions.computeIfAbsent(holding.priceDate(),
					date -> session(inputs, todayResult, today, date).map(computed -> computed.attribution().holdings().stream()
							.collect(Collectors.toMap(HoldingContribution::instrumentId, Function.identity()))).orElse(Map.of()))
					.get(holding.instrumentId());
			return session == null ? holding : holding.withLastSession(session);
		}).toList();
		return new AttributionComputation(new PeriodAttribution(
				day.period(), day.periodLabel(), day.baseDate(), day.asOfDate(), day.trackingStartDate(),
				day.clampedToTrackingStart(), day.currentPeriod(), day.prevAsOf(), day.nextAsOf(), day.baseNetWorth(),
				day.endNetWorth(), day.netWorthChange(), day.netContribution(), day.marketGain(), day.incomeGain(),
				day.investmentGain(), day.boughtAmount(), day.soldAmount(), day.cashFxGain(), day.returnRate(),
				holdings, day.accounts(), day.sessionNotice()), window.holdingDeltas());
	}

	/** The market day `date` as the previous-day view shows it; empty when nothing was recorded before it. */
	private static Optional<AttributionComputation> session(Inputs inputs, Result todayResult, LocalDate today, LocalDate date) {
		AttributionComputation computed = computeWindow(inputs, todayResult, today, AttributionPeriod.D1, date);
		return computed.attribution().baseDate().isBefore(date) ? Optional.of(computed) : Optional.empty();
	}

	private static AttributionComputation computeWindow(
			Inputs inputs, Result todayResult, LocalDate today, AttributionPeriod period, LocalDate requestedAsOf) {
		LocalDate trackingStartDate = inputs.transactions().stream()
				.map(LedgerTransaction::getTradeDate)
				.min(Comparator.naturalOrder())
				.orElse(null);

		if (trackingStartDate == null) {
			PeriodAttribution empty = new PeriodAttribution(
					period.code(), formatPeriodLabel(period, today, today, true),
					today, today, null, false, true, null, null,
					krw(todayResult.netWorth()), krw(todayResult.netWorth()),
					BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
					BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, null, List.of(), List.of(), null);
			return new AttributionComputation(empty, Map.of());
		}

		LocalDate latestEnd = latestEnd(inputs, todayResult, today, trackingStartDate, period);
		LocalDate endDate = resolveEndDate(requestedAsOf, latestEnd, trackingStartDate, period);
		boolean currentPeriod = isCurrentPeriod(period, endDate, latestEnd);
		Result endResult = endDate.equals(today)
				? todayResult
				: PortfolioValuator.valueAt(inputs, endDate);

		LocalDate requestedBase = requestedBaseDate(inputs, endResult, endDate, period);
		boolean clamped = requestedBase.isBefore(trackingStartDate);
		LocalDate effectiveBase = clamped ? trackingStartDate : requestedBase;

		Result baseResult = effectiveBase.equals(endDate)
				? endResult
				: PortfolioValuator.valueAt(inputs, effectiveBase);

		// Transactions strictly inside (effectiveBase, endDate] — excludes effectiveBase OPENING entries!
		List<LedgerTransaction> windowTxs = inputs.transactions().stream()
				.filter(tx -> tx.getTradeDate().isAfter(effectiveBase) && !tx.getTradeDate().isAfter(endDate))
				.toList();

		Map<UUID, List<LedgerTransaction>> transferLegs = inputs.transactions().stream()
				.filter(tx -> tx.getTransferGroupId() != null)
				.collect(Collectors.groupingBy(LedgerTransaction::getTransferGroupId));
		Set<Long> allAccountIds = inputs.accounts().stream().map(Account::getId).collect(Collectors.toSet());

		BigDecimal netContribution = BigDecimal.ZERO;
		BigDecimal incomeGain = BigDecimal.ZERO;
		BigDecimal bought = BigDecimal.ZERO;
		BigDecimal sold = BigDecimal.ZERO;
		BigDecimal cashFxGain = endResult.usdCashKrw().subtract(baseResult.usdCashKrw());

		Map<Long, BigDecimal> instrumentBuys = new HashMap<>();
		Map<Long, BigDecimal> instrumentSells = new HashMap<>();
		Map<Long, BigDecimal> instrumentDividends = new HashMap<>();
		Map<AccountInstrumentKey, BigDecimal> positionBuys = new HashMap<>();
		Map<AccountInstrumentKey, BigDecimal> positionSells = new HashMap<>();
		Map<AccountInstrumentKey, BigDecimal> positionDividends = new HashMap<>();
		Map<Long, BigDecimal> accountNetFlows = new HashMap<>();
		Map<Long, BigDecimal> accountIncomes = new HashMap<>();

		for (LedgerTransaction tx : windowTxs) {
			BigDecimal amt = tx.getAmount();
			Long accId = tx.getAccountId();
			Long instId = tx.getInstrumentId();
			AccountInstrumentKey posKey = instId == null ? null : new AccountInstrumentKey(accId, instId);
			if (tx.getAmountUsd() != null) {
				cashFxGain = cashFxGain.subtract(amt.multiply(BigDecimal.valueOf(HoldingsCalculator.cashDirection(tx))));
			}

			switch (tx.getType()) {
				case OPENING -> {
					netContribution = netContribution.add(amt);
					accountNetFlows.merge(accId, amt, BigDecimal::add);
					if (instId != null) {
						instrumentBuys.merge(instId, amt, BigDecimal::add);
						positionBuys.merge(posKey, amt, BigDecimal::add);
					}
				}
				case DEPOSIT -> {
					netContribution = netContribution.add(amt);
					accountNetFlows.merge(accId, amt, BigDecimal::add);
				}
				case WITHDRAW -> {
					netContribution = netContribution.subtract(amt);
					accountNetFlows.merge(accId, amt.negate(), BigDecimal::add);
				}
				case TRANSFER_IN -> {
					accountNetFlows.merge(accId, amt, BigDecimal::add);
					if (isExternalTransfer(tx, transferLegs, allAccountIds)) {
						netContribution = netContribution.add(amt);
					}
				}
				case TRANSFER_OUT -> {
					accountNetFlows.merge(accId, amt.negate(), BigDecimal::add);
					if (isExternalTransfer(tx, transferLegs, allAccountIds)) {
						netContribution = netContribution.subtract(amt);
					}
				}
				case BUY -> {
					bought = bought.add(amt);
					if (instId != null) {
						instrumentBuys.merge(instId, amt, BigDecimal::add);
						positionBuys.merge(posKey, amt, BigDecimal::add);
					}
				}
				case SELL -> {
					sold = sold.add(amt);
					if (instId != null) {
						instrumentSells.merge(instId, amt, BigDecimal::add);
						positionSells.merge(posKey, amt, BigDecimal::add);
					}
				}
				case DIVIDEND -> {
					incomeGain = incomeGain.add(amt);
					accountIncomes.merge(accId, amt, BigDecimal::add);
					if (instId != null) {
						instrumentDividends.merge(instId, amt, BigDecimal::add);
						positionDividends.merge(posKey, amt, BigDecimal::add);
					}
				}
				case INTEREST -> {
					incomeGain = incomeGain.add(amt);
					accountIncomes.merge(accId, amt, BigDecimal::add);
				}
				default -> {
					// FEE, TAX, LOAN_DRAW, LOAN_REPAY reflected directly in netWorth / marketGain
				}
			}
		}

		BigDecimal baseNetWorth = baseResult.netWorth();
		BigDecimal endNetWorth = endResult.netWorth();
		BigDecimal netWorthChange = endNetWorth.subtract(baseNetWorth);
		BigDecimal marketGain = netWorthChange.subtract(netContribution).subtract(incomeGain);
		BigDecimal investmentGain = marketGain.add(incomeGain);

		// Modified Dietz denominator avoids division blowups on large mid-period contributions
		BigDecimal dietzBase = baseNetWorth.add(netContribution.multiply(HALF));
		BigDecimal periodReturnRate = dietzBase.signum() > 0
				? percent(investmentGain.multiply(HUNDRED).divide(dietzBase, 8, RoundingMode.HALF_UP))
				: null;

		// 1. Consolidated per-instrument contributions (e.g. ISA + DC S&P500 summed into 1 row)
		Map<Long, BigDecimal> startByInst = new LinkedHashMap<>();
		for (HoldingValue hv : baseResult.holdings()) {
			startByInst.merge(hv.instrument().getId(), hv.valuation().marketValueKrw(), BigDecimal::add);
		}
		Map<Long, BigDecimal> endByInst = new LinkedHashMap<>();
		Map<Long, BigDecimal> endQtyByInst = new LinkedHashMap<>();
		Map<Long, Set<String>> accountsByInst = new LinkedHashMap<>();
		Map<Long, LocalDate> priceDateByInst = new HashMap<>();
		for (HoldingValue hv : endResult.holdings()) {
			Long instId = hv.instrument().getId();
			priceDateByInst.put(instId, hv.priceDate());
			endByInst.merge(instId, hv.valuation().marketValueKrw(), BigDecimal::add);
			endQtyByInst.merge(instId, hv.position().quantity(), BigDecimal::add);
			accountsByInst.computeIfAbsent(instId, k -> new LinkedHashSet<>()).add(hv.account().getName());
		}

		Set<Long> involvedInstrumentIds = new LinkedHashSet<>();
		involvedInstrumentIds.addAll(endByInst.keySet());
		involvedInstrumentIds.addAll(startByInst.keySet());
		involvedInstrumentIds.addAll(instrumentBuys.keySet());
		involvedInstrumentIds.addAll(instrumentSells.keySet());
		involvedInstrumentIds.addAll(instrumentDividends.keySet());

		List<HoldingContribution> holdingContributions = new ArrayList<>();
		for (Long instId : involvedInstrumentIds) {
			Instrument inst = inputs.instruments().get(instId);
			if (inst == null) {
				continue;
			}
			BigDecimal startVal = startByInst.getOrDefault(instId, BigDecimal.ZERO);
			BigDecimal endVal = endByInst.getOrDefault(instId, BigDecimal.ZERO);
			BigDecimal buys = instrumentBuys.getOrDefault(instId, BigDecimal.ZERO);
			BigDecimal sells = instrumentSells.getOrDefault(instId, BigDecimal.ZERO);
			BigDecimal divs = instrumentDividends.getOrDefault(instId, BigDecimal.ZERO);
			BigDecimal contribution = endVal.subtract(startVal).subtract(buys.subtract(sells)).add(divs);

			BigDecimal denom = startVal.add(buys);
			BigDecimal retPct = denom.signum() > 0
					? percent(contribution.multiply(HUNDRED).divide(denom, 8, RoundingMode.HALF_UP))
					: null;
			BigDecimal endQty = endQtyByInst.getOrDefault(instId, BigDecimal.ZERO);
			int accCount = accountsByInst.getOrDefault(instId, Set.of()).size();

			holdingContributions.add(new HoldingContribution(
					instId,
					inst.getSymbol(),
					inst.getName(),
					plain(endQty),
					accCount,
					krw(startVal),
					krw(endVal),
					krw(contribution),
					retPct,
					priceDateByInst.get(instId),
					null,
					null));
		}
		holdingContributions.sort(Comparator.comparing(HoldingContribution::contributionKrw).reversed()
				.thenComparing(HoldingContribution::endValueKrw, Comparator.reverseOrder()));

		// 2. Per-account contributions
		List<AccountContribution> accountContributions = new ArrayList<>();
		for (Account acc : inputs.accounts()) {
			if (acc.getAccountType() == AccountType.LOAN) {
				continue;
			}
			BigDecimal startVal = baseResult.accountValues().getOrDefault(acc.getId(), BigDecimal.ZERO);
			BigDecimal endVal = endResult.accountValues().getOrDefault(acc.getId(), BigDecimal.ZERO);
			if (startVal.signum() == 0 && endVal.signum() == 0) {
				continue;
			}
			BigDecimal flow = accountNetFlows.getOrDefault(acc.getId(), BigDecimal.ZERO);
			BigDecimal inc = accountIncomes.getOrDefault(acc.getId(), BigDecimal.ZERO);
			BigDecimal totalChange = endVal.subtract(startVal);
			BigDecimal gain = totalChange.subtract(flow);
			BigDecimal denom = startVal.add(flow.max(BigDecimal.ZERO).multiply(HALF));
			BigDecimal retPct = denom.signum() > 0
					? percent(gain.multiply(HUNDRED).divide(denom, 8, RoundingMode.HALF_UP))
					: null;

			accountContributions.add(new AccountContribution(
					acc.getId(),
					acc.getName(),
					acc.getAccountType(),
					krw(startVal),
					krw(endVal),
					krw(flow),
					krw(gain),
					krw(inc),
					retPct));
		}
		accountContributions.sort(Comparator.comparing(AccountContribution::investmentGainKrw).reversed());

		// 3. Per-(account, instrument) holding deltas for the Holdings table/card view
		Map<AccountInstrumentKey, BigDecimal> startByPos = new HashMap<>();
		for (HoldingValue hv : baseResult.holdings()) {
			startByPos.put(new AccountInstrumentKey(hv.account().getId(), hv.instrument().getId()),
					hv.valuation().marketValueKrw());
		}
		Map<AccountInstrumentKey, HoldingPeriodDelta> holdingDeltas = new HashMap<>();
		for (HoldingValue hv : endResult.holdings()) {
			AccountInstrumentKey key = new AccountInstrumentKey(hv.account().getId(), hv.instrument().getId());
			BigDecimal startVal = startByPos.getOrDefault(key, BigDecimal.ZERO);
			BigDecimal endVal = hv.valuation().marketValueKrw();
			BigDecimal buys = positionBuys.getOrDefault(key, BigDecimal.ZERO);
			BigDecimal sells = positionSells.getOrDefault(key, BigDecimal.ZERO);
			BigDecimal divs = positionDividends.getOrDefault(key, BigDecimal.ZERO);
			BigDecimal delta = endVal.subtract(startVal).subtract(buys.subtract(sells)).add(divs);
			BigDecimal denom = startVal.add(buys);
			BigDecimal retPct = denom.signum() > 0
					? percent(delta.multiply(HUNDRED).divide(denom, 8, RoundingMode.HALF_UP))
					: null;
			holdingDeltas.put(key, new HoldingPeriodDelta(krw(delta), retPct));
		}

		LocalDate prevAsOf = effectiveBase.isAfter(trackingStartDate) ? effectiveBase : null;
		LocalDate nextAsOf = currentPeriod ? null : resolveNextAsOf(inputs, endResult, period, endDate, latestEnd);
		String periodLabel = formatPeriodLabel(period, effectiveBase,
				period == AttributionPeriod.D1 && currentPeriod ? lastPriceDate(endResult, endDate) : endDate,
				currentPeriod && endDate.equals(today));
		String sessionNotice = currentPeriod && endDate.isBefore(today) ? firstSessionNotice(todayResult, today, period) : null;

		PeriodAttribution attribution = new PeriodAttribution(
				period.code(),
				periodLabel,
				effectiveBase,
				endDate,
				trackingStartDate,
				clamped,
				currentPeriod,
				prevAsOf,
				nextAsOf,
				krw(baseNetWorth),
				krw(endNetWorth),
				krw(netWorthChange),
				krw(netContribution),
				krw(marketGain),
				krw(incomeGain),
				krw(investmentGain),
				krw(bought),
				krw(sold),
				krw(cashFxGain),
				periodReturnRate,
				holdingContributions,
				accountContributions,
				sessionNotice);

		return new AttributionComputation(attribution, holdingDeltas);
	}

	/**
	 * Labels each holding's 1D change. A session on or before `base` is not in today's delta, so it is taken from the
	 * same calculation the previous-day view uses. Holdings without a usable session are left out.
	 */
	public static Map<AccountInstrumentKey, DayChange> dayChanges(
			Inputs inputs, Result todayResult, LocalDate base, ZonedDateTime now) {
		LocalDate today = now.toLocalDate();
		Map<LocalDate, Map<AccountInstrumentKey, HoldingPeriodDelta>> sessions = new HashMap<>();
		Map<AccountInstrumentKey, DayChange> changes = new HashMap<>();
		for (HoldingValue hv : todayResult.holdings()) {
			LocalDate session = hv.priceDate();
			if (session == null) {
				continue;
			}
			AccountInstrumentKey key = new AccountInstrumentKey(hv.account().getId(), hv.instrument().getId());
			String label = PortfolioMarketHours.dayLabel(hv.instrument().getMarket(), session, now);
			if (session.isAfter(base)) {
				changes.put(key, new DayChange(label, null, null, null));
				continue;
			}
			HoldingPeriodDelta delta = sessions.computeIfAbsent(session, date -> session(inputs, todayResult, today, date)
					.map(AttributionComputation::holdingDeltas).orElse(Map.of())).get(key);
			if (delta == null) {
				continue;
			}
			boolean traded = inputs.transactions().stream().anyMatch(tx -> tx.getTradeDate().isAfter(base)
					&& key.equals(new AccountInstrumentKey(tx.getAccountId(), tx.getInstrumentId())));
			changes.put(key, new DayChange(label, delta.changeKrw(), delta.returnRatePct(),
					hv.instrument().isForeignCurrency() && !traded ? "오늘 환율" : "오늘"));
		}
		return changes;
	}

	/**
	 * Where the newest period ends. A month or year without a market day so far would read 0% everywhere, so until its
	 * first one the finished period stays. Goes by stored prices, as an unlisted holiday has none; a trade also proves
	 * that the market has opened.
	 */
	private static LocalDate latestEnd(
			Inputs inputs, Result todayResult, LocalDate today, LocalDate trackingStartDate, AttributionPeriod period) {
		LocalDate lastSession = lastPriceDate(todayResult, today);
		LocalDate end = switch (period) {
			case M1 -> YearMonth.from(lastSession).atEndOfMonth();
			case Y1 -> LocalDate.of(lastSession.getYear(), 12, 31);
			default -> today;
		};
		boolean tradedSince = inputs.transactions().stream().anyMatch(tx -> tx.getTradeDate().isAfter(end)
				&& (tx.getType() == TransactionType.BUY || tx.getType() == TransactionType.SELL));
		return end.isBefore(today) && !end.isBefore(trackingStartDate) && !tradedSince ? end : today;
	}

	private static LocalDate lastPriceDate(Result result, LocalDate fallback) {
		return result.holdings().stream().map(HoldingValue::priceDate).filter(Objects::nonNull)
				.max(Comparator.naturalOrder()).orElse(fallback);
	}

	private static String firstSessionNotice(Result todayResult, LocalDate today, AttributionPeriod period) {
		LocalDate first = today;
		while (!opensOn(todayResult, first)) {
			first = first.plusDays(1);
		}
		return "%s 첫 장은 %d/%d(%s)".formatted(
				period == AttributionPeriod.M1 ? today.getMonthValue() + "월" : today.getYear() + "년",
				first.getMonthValue(), first.getDayOfMonth(), first.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.KOREAN));
	}

	private static boolean opensOn(Result todayResult, LocalDate date) {
		return todayResult.holdings().stream()
				.anyMatch(hv -> PortfolioMarketCalendar.isTradingDay(hv.instrument().getMarket(), date));
	}

	private static LocalDate resolveEndDate(
			LocalDate requestedAsOf, LocalDate today, LocalDate trackingStartDate, AttributionPeriod period) {
		if (requestedAsOf == null || !requestedAsOf.isBefore(today)) {
			return today;
		}
		LocalDate candidate = requestedAsOf.isBefore(trackingStartDate) ? trackingStartDate : requestedAsOf;
		return switch (period) {
			case M1 -> {
				YearMonth ym = YearMonth.from(candidate);
				yield ym.isBefore(YearMonth.from(today)) ? ym.atEndOfMonth() : today;
			}
			case Y1 -> candidate.getYear() < today.getYear() ? LocalDate.of(candidate.getYear(), 12, 31) : today;
			default -> candidate;
		};
	}

	private static boolean isCurrentPeriod(AttributionPeriod period, LocalDate endDate, LocalDate today) {
		return switch (period) {
			case M1 -> !YearMonth.from(endDate).isBefore(YearMonth.from(today));
			case Y1 -> endDate.getYear() >= today.getYear();
			default -> !endDate.isBefore(today);
		};
	}

	private static LocalDate resolveNextAsOf(
			Inputs inputs, Result endResult, AttributionPeriod period, LocalDate endDate, LocalDate today) {
		LocalDate next = switch (period) {
			case D1 -> nextTradingPriceDate(inputs, endResult, endDate, today);
			case W1 -> endDate.plusDays(7);
			case M1 -> YearMonth.from(endDate).plusMonths(1).atEndOfMonth();
			case Y1 -> LocalDate.of(endDate.getYear() + 1, 12, 31);
		};
		return next.isAfter(today) ? today : next;
	}

	private static LocalDate nextTradingPriceDate(Inputs inputs, Result endResult, LocalDate endDate, LocalDate today) {
		LocalDate nextDate = null;
		for (HoldingValue hv : endResult.holdings()) {
			NavigableMap<LocalDate, Price> series = inputs.pricesByInstrument().get(hv.instrument().getId());
			if (series == null) {
				continue;
			}
			LocalDate higher = series.higherKey(endDate);
			if (higher != null && !higher.isAfter(today) && (nextDate == null || higher.isBefore(nextDate))) {
				nextDate = higher;
			}
		}
		return nextDate != null ? nextDate : today;
	}

	private static String formatPeriodLabel(
			AttributionPeriod period, LocalDate baseDate, LocalDate endDate, boolean currentPeriod) {
		return switch (period) {
			case D1 -> {
				String dow = endDate.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.KOREAN);
				yield currentPeriod
						? "%d/%d (%s)".formatted(endDate.getMonthValue(), endDate.getDayOfMonth(), dow)
						: "%d.%02d.%02d (%s)".formatted(endDate.getYear(), endDate.getMonthValue(), endDate.getDayOfMonth(), dow);
			}
			case W1 -> "%d/%d ~ %d/%d".formatted(
					baseDate.getMonthValue(), baseDate.getDayOfMonth(),
					endDate.getMonthValue(), endDate.getDayOfMonth());
			case M1 -> "%d년 %d월%s".formatted(
					endDate.getYear(), endDate.getMonthValue(), currentPeriod ? " (진행 중)" : "");
			case Y1 -> "%d년%s".formatted(endDate.getYear(), currentPeriod ? " (진행 중)" : " 결산");
		};
	}

	private static LocalDate requestedBaseDate(
			Inputs inputs, Result todayResult, LocalDate today, AttributionPeriod period) {
		return switch (period) {
			case D1 -> previousTradingPriceDate(inputs, todayResult, today);
			case W1 -> lastPriceDate(todayResult, today).minusDays(7);
			case M1 -> today.withDayOfMonth(1).minusDays(1);
			case Y1 -> today.withDayOfYear(1).minusDays(1);
		};
	}

	/**
	 * For 1D attribution, picks the most recent stored price date strictly before the latest held price date
	 * so weekends/pre-market still show the last completed trading session's change instead of 0.
	 */
	private static LocalDate previousTradingPriceDate(Inputs inputs, Result todayResult, LocalDate today) {
		LocalDate latestHeldPriceDate = null;
		for (HoldingValue hv : todayResult.holdings()) {
			if (hv.priceDate() != null && (latestHeldPriceDate == null || hv.priceDate().isAfter(latestHeldPriceDate))) {
				latestHeldPriceDate = hv.priceDate();
			}
		}
		LocalDate reference = latestHeldPriceDate == null ? today : latestHeldPriceDate;
		LocalDate prevDate = null;
		for (HoldingValue hv : todayResult.holdings()) {
			NavigableMap<LocalDate, Price> series = inputs.pricesByInstrument().get(hv.instrument().getId());
			if (series == null) {
				continue;
			}
			LocalDate lower = series.lowerKey(reference);
			if (lower != null && (prevDate == null || lower.isAfter(prevDate))) {
				prevDate = lower;
			}
		}
		return prevDate != null ? prevDate : today.minusDays(1);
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
