package com.myhome.backend.domain.portfolio.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

/**
 * Pure quantitative metrics calculator over daily OHLCV candles.
 * Keeps all percentage / moving-average / drawdown math in deterministic Java rather than delegating arithmetic to an LLM.
 */
public final class CandleMetricsCalculator {

	/** A few missing days are fine, but ten days of prices must not be reported as a 60-day figure. */
	private static final int MIN_CANDLES_FOR_60D = 55;

	private CandleMetricsCalculator() {
	}

	public record DailyCandle(
			LocalDate date,
			BigDecimal open,
			BigDecimal high,
			BigDecimal low,
			BigDecimal close,
			BigDecimal volume
	) {
	}

	public record CandleMetrics(
			BigDecimal latestClose,
			BigDecimal return1dPct,
			BigDecimal return5dPct,
			BigDecimal return20dPct,
			BigDecimal return60dPct,
			BigDecimal ma20,
			BigDecimal ma20DisparityPct,
			BigDecimal high60d,
			BigDecimal low60d,
			BigDecimal drawdownFromHigh60dPct,
			BigDecimal volumeRatio20d
	) {
	}

	public static CandleMetrics compute(List<DailyCandle> input) {
		if (input == null || input.isEmpty()) {
			return null;
		}
		List<DailyCandle> sorted = input.stream()
				.filter(c -> c.date() != null && c.close() != null && c.close().signum() > 0)
				.sorted(Comparator.comparing(DailyCandle::date))
				.toList();
		if (sorted.isEmpty()) {
			return null;
		}

		int n = sorted.size();
		DailyCandle latest = sorted.get(n - 1);
		BigDecimal latestClose = latest.close();

		BigDecimal return1d = n >= 2 ? pctChange(sorted.get(n - 2).close(), latestClose) : null;
		BigDecimal return5d = n >= 6 ? pctChange(sorted.get(n - 6).close(), latestClose) : null;
		BigDecimal return20d = n >= 21 ? pctChange(sorted.get(n - 21).close(), latestClose) : null;
		boolean has60d = n >= MIN_CANDLES_FOR_60D;
		BigDecimal return60d = has60d ? pctChange(sorted.get(Math.max(0, n - 60)).close(), latestClose) : null;

		BigDecimal ma20 = null;
		BigDecimal ma20Disparity = null;
		if (n >= 20) {
			BigDecimal sum = BigDecimal.ZERO;
			for (int i = n - 20; i < n; i++) {
				sum = sum.add(sorted.get(i).close());
			}
			ma20 = sum.divide(BigDecimal.valueOf(20), 4, RoundingMode.HALF_UP);
			ma20Disparity = pctChange(ma20, latestClose);
		}

		int windowStart = Math.max(0, n - 60);
		BigDecimal high60d = null;
		BigDecimal low60d = null;
		for (int i = windowStart; has60d && i < n; i++) {
			DailyCandle c = sorted.get(i);
			BigDecimal h = c.high() != null && c.high().signum() > 0 ? c.high() : c.close();
			BigDecimal l = c.low() != null && c.low().signum() > 0 ? c.low() : c.close();
			if (high60d == null || h.compareTo(high60d) > 0) {
				high60d = h;
			}
			if (low60d == null || l.compareTo(low60d) < 0) {
				low60d = l;
			}
		}
		BigDecimal drawdown60d = high60d != null && high60d.signum() > 0
				? pctChange(high60d, latestClose)
				: null;

		BigDecimal volumeRatio20d = null;
		if (n >= 20 && latest.volume() != null && latest.volume().signum() > 0) {
			BigDecimal volSum = BigDecimal.ZERO;
			int volCount = 0;
			for (int i = n - 20; i < n; i++) {
				BigDecimal v = sorted.get(i).volume();
				if (v != null && v.signum() > 0) {
					volSum = volSum.add(v);
					volCount++;
				}
			}
			if (volCount > 0 && volSum.signum() > 0) {
				BigDecimal avgVol = volSum.divide(BigDecimal.valueOf(volCount), 4, RoundingMode.HALF_UP);
				volumeRatio20d = latest.volume().divide(avgVol, 2, RoundingMode.HALF_UP);
			}
		}

		return new CandleMetrics(
				latestClose,
				return1d,
				return5d,
				return20d,
				return60d,
				ma20,
				ma20Disparity,
				high60d,
				low60d,
				drawdown60d,
				volumeRatio20d);
	}

	private static BigDecimal pctChange(BigDecimal base, BigDecimal current) {
		if (base == null || base.signum() <= 0 || current == null) {
			return null;
		}
		return current.subtract(base)
				.multiply(BigDecimal.valueOf(100))
				.divide(base, 2, RoundingMode.HALF_UP);
	}
}
