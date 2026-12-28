package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;

/**
 * "What if the same money had gone into the market on the same days?" Each purchase buys the index fund for the same
 * amount, and each sale sells the same share of it. Price only: dividends are left out on both sides. Pure; no I/O.
 */
final class MarketTwin {

	/** Longer than any market holiday. An older price means the day is not covered. */
	private static final int MAX_PRICE_AGE_DAYS = 10;

	private MarketTwin() {
	}

	/** All in KRW. mine and market are what came back from sales plus what is still held. */
	record Result(BigDecimal invested, BigDecimal mine, BigDecimal market) {
		Result plus(Result other) {
			return new Result(invested.add(other.invested), mine.add(other.mine), market.add(other.market));
		}

		BigDecimal minePct() {
			return pct(mine);
		}

		BigDecimal marketPct() {
			return pct(market);
		}

		private BigDecimal pct(BigDecimal value) {
			return value.subtract(invested).multiply(BigDecimal.valueOf(100)).divide(invested, 2, RoundingMode.HALF_UP);
		}
	}

	/**
	 * trades: one stock in replay order. An opening balance has no known purchase date, so it starts at what it was
	 * worth on the opening day (stock close x market FX), not at the owner's average. fx is null for KRW stocks.
	 * Null when a needed price is missing.
	 */
	static Result compare(
			List<LedgerTransaction> trades, BigDecimal valueNow, LocalDate asOf, BigDecimal fxNow,
			NavigableMap<LocalDate, BigDecimal> stock, NavigableMap<LocalDate, BigDecimal> index,
			NavigableMap<LocalDate, BigDecimal> fx) {
		Map<Long, BigDecimal> shares = new HashMap<>();
		Map<Long, BigDecimal> units = new HashMap<>();
		BigDecimal invested = BigDecimal.ZERO;
		BigDecimal mine = valueNow;
		BigDecimal market = BigDecimal.ZERO;

		for (LedgerTransaction trade : trades) {
			Long account = trade.getAccountId();
			BigDecimal indexClose = closeOn(index, trade.getTradeDate());
			switch (trade.getType()) {
				case OPENING, BUY -> {
					boolean opening = trade.getType() == LedgerTransaction.TransactionType.OPENING;
					BigDecimal rate = trade.getFxRate();
					BigDecimal money = trade.getAmount();
					if (opening) {
						BigDecimal close = closeOn(stock, trade.getTradeDate());
						BigDecimal marketRate = fx == null ? null : closeOn(fx, trade.getTradeDate());
						rate = marketRate == null ? rate : marketRate;
						money = close == null ? null : trade.getQuantity().multiply(close).multiply(rate);
					}
					if (money == null || indexClose == null) {
						return null;
					}
					invested = invested.add(money);
					shares.merge(account, trade.getQuantity(), BigDecimal::add);
					units.merge(account, money.divide(indexClose.multiply(rate), 12, RoundingMode.HALF_UP), BigDecimal::add);
				}
				case SELL -> {
					if (indexClose == null) {
						return null;
					}
					BigDecimal soldUnits = units.get(account).multiply(trade.getQuantity())
							.divide(shares.get(account), 12, RoundingMode.HALF_UP);
					shares.merge(account, trade.getQuantity().negate(), BigDecimal::add);
					units.merge(account, soldUnits.negate(), BigDecimal::add);
					mine = mine.add(trade.getAmount());
					market = market.add(soldUnits.multiply(indexClose).multiply(trade.getFxRate()));
				}
				default -> {
				}
			}
		}

		BigDecimal indexNow = closeOn(index, asOf);
		if (indexNow == null || invested.signum() <= 0) {
			return null;
		}
		BigDecimal held = units.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
		return new Result(invested, mine, market.add(held.multiply(indexNow).multiply(fxNow)));
	}

	static BigDecimal closeOn(NavigableMap<LocalDate, BigDecimal> closes, LocalDate date) {
		Map.Entry<LocalDate, BigDecimal> entry = closes == null ? null : closes.floorEntry(date);
		return entry == null || entry.getKey().isBefore(date.minusDays(MAX_PRICE_AGE_DAYS)) ? null : entry.getValue();
	}
}
