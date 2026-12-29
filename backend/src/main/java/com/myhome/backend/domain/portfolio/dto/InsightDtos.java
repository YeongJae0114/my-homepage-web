package com.myhome.backend.domain.portfolio.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.myhome.backend.domain.portfolio.client.TossInvestClient.InvestorFlow;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.SectionFact;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction.TransactionType;
import com.myhome.backend.domain.portfolio.service.CandleMetricsCalculator.CandleMetrics;
import com.myhome.backend.domain.portfolio.service.CandleMetricsCalculator.DailyCandle;
import com.myhome.backend.domain.portfolio.service.ReportSections;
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

	/** positionIn52wPct is 0 at the 52-week low and 100 at the high. Null figures are ones KIS does not have. */
	public record Valuation(
			BigDecimal per,
			BigDecimal pbr,
			BigDecimal high52w,
			BigDecimal low52w,
			BigDecimal positionIn52wPct
	) {
	}

	/** How many percentage points more (or less) than the benchmark the price moved over the same days. */
	public record MarketComparison(String benchmark, BigDecimal excess20dPct, BigDecimal excess60dPct) {
	}

	/** One buy, sell or opening balance. avgPriceAfter covers all accounts and is null once everything is sold. */
	public record TradeRecord(
			Long id,
			LocalDate date,
			TransactionType type,
			Long accountId,
			BigDecimal quantity,
			BigDecimal price,
			BigDecimal quantityAfter,
			BigDecimal avgPriceAfter,
			String memo
	) {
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
			Valuation valuation,
			MarketComparison marketComparison,
			List<CandlePoint> candles,
			List<TradeRecord> trades,
			OffsetDateTime fetchedAt
	) {
		/** The figures above, written out for reading. */
		@JsonProperty("facts")
		public List<SectionFact> facts() {
			return metrics == null ? List.of() : ReportSections.stockFacts(this, tradingCurrency);
		}
	}

	/** AI's reading of the figures. The levels are one of a fixed few words; facts are exactly what the AI was given, as of priceDate. */
	public record StockJudgement(String summary, String priceLevel, List<String> priceReasons, String riskLevel,
			List<String> riskReasons, String watch, List<SectionFact> facts, LocalDate priceDate, OffsetDateTime writtenAt) {
	}
}
