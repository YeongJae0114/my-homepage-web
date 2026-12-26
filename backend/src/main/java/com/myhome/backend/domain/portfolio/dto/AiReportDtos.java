package com.myhome.backend.domain.portfolio.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.myhome.backend.domain.portfolio.entity.AiReport;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportDataSource;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportStatus;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public final class AiReportDtos {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	private AiReportDtos() {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record StructuredReportContent(
			String headline,
			String overallSummary,
			String marketContext,
			String ongoingContextSummary,
			String finalEasySummary,
			List<RiskAlert> riskAlerts,
			List<HoldingAnalysis> holdingAnalyses,
			List<WatchlistSignal> watchlistSignals,
			List<MarketSpotlight> marketSpotlights,
			List<String> actionChecklist,
			DirectionalBriefings directionalBriefings,
			/** Statements the server dropped because the input did not support them. Null on older reports. */
			Integer removedCount,
			/** Weekly report only. Calculated by the server, not by the AI. */
			List<OpinionResult> opinionResults,
			/** Filled in by the server, not by the AI. Null on older reports. */
			List<ReportSection> sections,
			/** The owner's account and stocks. Every other summary is about the market only. Null on older reports. */
			String mySummary
	) {
		public StructuredReportContent(String headline, String overallSummary, String marketContext,
				String ongoingContextSummary, String finalEasySummary, List<RiskAlert> riskAlerts,
				List<HoldingAnalysis> holdingAnalyses, List<WatchlistSignal> watchlistSignals,
				List<MarketSpotlight> marketSpotlights, List<String> actionChecklist) {
			this(headline, overallSummary, marketContext, ongoingContextSummary, finalEasySummary,
					riskAlerts, holdingAnalyses, watchlistSignals, marketSpotlights, actionChecklist, null, null, null, null, null);
		}
	}

	/**
	 * A topic made of plain values, such as indicators per stock. The report page shows it as its own tab and
	 * Discord sends it as its own message, so a new topic needs no new screen code.
	 */
	public record ReportSection(String id, String title, ReportGroup group, List<SectionItem> items) {
	}

	/** The two halves of a report: what the AI found out about the market, and the owner's own stocks. */
	public enum ReportGroup { MARKET, MINE }

	public record SectionItem(String name, List<SectionFact> facts) {
	}

	public record SectionFact(String label, String value) {
	}

	/** How prices moved some weeks after the coach called a stock positive or risky. matched = moved the way it said. */
	public record OpinionResult(boolean positive, int weeks, int count, int matched, BigDecimal averageChangePct) {
	}

	public enum BriefingDirection { BULLISH, BEARISH }

	public record DirectionalBriefings(LocalDate tradingDate, BriefingSide bullish, BriefingSide bearish) {
	}

	public record BriefingSide(String model, List<StockReason> items, String errorMessage) {
	}

	public record StockReason(String symbol, String name, BigDecimal changePct, String priceSource,
			String comparisonName, BigDecimal comparisonPct, String event, String explanation,
			String watchPoint, List<BriefingSource> sources) {
	}

	public record BriefingSource(String publisher, String title, String url, OffsetDateTime publishedAt) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record RiskAlert(String severity, String sentiment, String title, String detail,
			List<String> evidenceIds, List<BriefingSource> sources) {
		public RiskAlert(String severity, String title, String detail) {
			this(severity, null, title, detail);
		}

		public RiskAlert(String severity, String sentiment, String title, String detail) {
			this(severity, sentiment, title, detail, null, null);
		}
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record HoldingAnalysis(String symbol, String name, String stance, String summary, String watchPoint) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record WatchlistSignal(String symbol, String name, String stance, String summary, String actionNote) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record MarketSpotlight(
			String symbol,
			String name,
			String sector,
			String sentiment,
			String changeSummary,
			String whyHot,
			String relationToMe,
			List<String> evidenceIds,
			List<BriefingSource> sources
	) {
		public MarketSpotlight(String symbol, String name, String sector, String sentiment, String changeSummary,
				String whyHot, String relationToMe) {
			this(symbol, name, sector, sentiment, changeSummary, whyHot, relationToMe, null, null);
		}
	}

	public record AiReportSummaryResponse(
			Long id,
			LocalDate reportDate,
			ReportType reportType,
			ReportStatus status,
			String modelName,
			ReportDataSource marketDataSource,
			String headline,
			String errorMessage,
			OffsetDateTime createdAt,
			OffsetDateTime completedAt
	) {
		public static AiReportSummaryResponse from(AiReport report) {
			return new AiReportSummaryResponse(
					report.getId(),
					report.getReportDate(),
					report.getReportType(),
					report.getStatus(),
					report.getModelName(),
					report.getMarketDataSource(),
					report.getHeadline(),
					report.getErrorMessage(),
					report.getCreatedAt() == null ? null : OffsetDateTime.ofInstant(report.getCreatedAt(), SEOUL),
					report.getCompletedAt() == null ? null : OffsetDateTime.ofInstant(report.getCompletedAt(), SEOUL));
		}
	}

	public record AiReportPageResponse(
			List<AiReportSummaryResponse> items,
			int page,
			int size,
			long totalElements,
			int totalPages,
			boolean hasNext,
			Map<String, Long> categoryCounts
	) {
	}

	public record AiReportDetailResponse(
			Long id,
			LocalDate reportDate,
			ReportType reportType,
			ReportStatus status,
			String modelName,
			ReportDataSource marketDataSource,
			String headline,
			StructuredReportContent content,
			String errorMessage,
			OffsetDateTime createdAt,
			OffsetDateTime completedAt
	) {
		public static AiReportDetailResponse from(AiReport report, StructuredReportContent content) {
			return new AiReportDetailResponse(
					report.getId(),
					report.getReportDate(),
					report.getReportType(),
					report.getStatus(),
					report.getModelName(),
					report.getMarketDataSource(),
					report.getHeadline(),
					content,
					report.getErrorMessage(),
					report.getCreatedAt() == null ? null : OffsetDateTime.ofInstant(report.getCreatedAt(), SEOUL),
					report.getCompletedAt() == null ? null : OffsetDateTime.ofInstant(report.getCompletedAt(), SEOUL));
		}
	}
}
