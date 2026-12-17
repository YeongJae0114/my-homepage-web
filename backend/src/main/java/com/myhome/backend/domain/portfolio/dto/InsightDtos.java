package com.myhome.backend.domain.portfolio.dto;

import com.myhome.backend.domain.portfolio.client.TossInvestClient.InvestorFlow;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.service.CandleMetricsCalculator.CandleMetrics;
import com.myhome.backend.domain.portfolio.service.CandleMetricsCalculator.DailyCandle;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

public final class InsightDtos {

	private InsightDtos() {
	}

	public record CandlePoint(
			LocalDate date,
			BigDecimal open,
			BigDecimal high,
			BigDecimal low,
			BigDecimal close,
			BigDecimal volume
	) {
		public static CandlePoint from(DailyCandle candle) {
			return new CandlePoint(
					candle.date(),
					PortfolioNumbers.plain(candle.open()),
					PortfolioNumbers.plain(candle.high()),
					PortfolioNumbers.plain(candle.low()),
					PortfolioNumbers.plain(candle.close()),
					PortfolioNumbers.plain(candle.volume()));
		}
	}

	public record InstrumentInsightResponse(
			Long instrumentId,
			String symbol,
			String name,
			Market market,
			String tradingCurrency,
			String source,
			String range,
			BigDecimal holdingQuantity,
			BigDecimal avgBuyPriceLocal,
			BigDecimal returnFromAvgPct,
			BigDecimal periodReturnPct,
			BigDecimal periodHigh,
			BigDecimal periodLow,
			CandleMetrics metrics,
			List<String> warnings,
			InvestorFlow investorFlow,
			List<CandlePoint> candles,
			OffsetDateTime fetchedAt
	) {
	}
}
