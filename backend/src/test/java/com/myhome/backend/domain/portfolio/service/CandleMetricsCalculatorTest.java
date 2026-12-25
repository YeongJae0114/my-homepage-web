package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhome.backend.domain.portfolio.service.CandleMetricsCalculator.CandleMetrics;
import com.myhome.backend.domain.portfolio.service.CandleMetricsCalculator.DailyCandle;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CandleMetricsCalculatorTest {

	@Test
	void computesReturnsMovingAverageDisparityDrawdownAndVolumeRatio() {
		List<DailyCandle> candles = new ArrayList<>();
		LocalDate start = LocalDate.of(2026, 10, 1);
		// Build 60 daily candles: days 0..58 at close=100, high=120, low=95, vol=1000; day 59 at close=110, vol=2900
		for (int i = 0; i < 59; i++) {
			candles.add(new DailyCandle(
					start.plusDays(i),
					new BigDecimal("100"),
					new BigDecimal("120"),
					new BigDecimal("95"),
					new BigDecimal("100"),
					new BigDecimal("1000")));
		}
		candles.add(new DailyCandle(
				start.plusDays(59),
				new BigDecimal("102"),
				new BigDecimal("112"),
				new BigDecimal("100"),
				new BigDecimal("110"),
				new BigDecimal("2900")));

		CandleMetrics metrics = CandleMetricsCalculator.compute(candles);

		assertThat(metrics).isNotNull();
		assertThat(metrics.latestClose()).isEqualByComparingTo("110");
		assertThat(metrics.return1dPct()).isEqualByComparingTo("10.00");
		assertThat(metrics.return5dPct()).isEqualByComparingTo("10.00");
		assertThat(metrics.return20dPct()).isEqualByComparingTo("10.00");
		assertThat(metrics.return60dPct()).isEqualByComparingTo("10.00");
		// MA20 = (19 * 100 + 110) / 20 = 100.5 -> disparity = (110 - 100.5) / 100.5 * 100 = 9.45%
		assertThat(metrics.ma20()).isEqualByComparingTo("100.5");
		assertThat(metrics.ma20DisparityPct()).isEqualByComparingTo("9.45");
		// 60d high = 120 -> drawdown = (110 - 120) / 120 * 100 = -8.33%
		assertThat(metrics.high60d()).isEqualByComparingTo("120");
		assertThat(metrics.low60d()).isEqualByComparingTo("95");
		assertThat(metrics.drawdownFromHigh60dPct()).isEqualByComparingTo("-8.33");
		// 20d avg volume = (19 * 1000 + 2900) / 20 = 1095 -> 2900 / 1095 = 2.65x
		assertThat(metrics.volumeRatio20d()).isEqualByComparingTo("2.65");

		// A stock added a month ago has no 60-day figures; the shorter ones still work.
		CandleMetrics recent = CandleMetricsCalculator.compute(candles.subList(30, 60));
		assertThat(recent.return20dPct()).isEqualByComparingTo("10.00");
		assertThat(recent.return60dPct()).isNull();
		assertThat(recent.high60d()).isNull();
		assertThat(recent.low60d()).isNull();
		assertThat(recent.drawdownFromHigh60dPct()).isNull();
	}
}
