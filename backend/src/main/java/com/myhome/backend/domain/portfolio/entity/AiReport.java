package com.myhome.backend.domain.portfolio.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "portfolio_ai_reports")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AiReport {

	public enum ReportType { MORNING_BRIEF, DAILY_BRIEF, WEEKLY, ON_DEMAND }

	public enum ReportStatus { GENERATING, READY, FAILED }

	public enum ReportDataSource { TOSS_AND_KIS, KIS_ONLY }

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false)
	private LocalDate reportDate;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private ReportType reportType;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private ReportStatus status;

	@Column(nullable = false, length = 60)
	private String modelName;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private ReportDataSource marketDataSource;

	@Column(length = 300)
	private String headline;

	@Column(columnDefinition = "text")
	private String contentJson;

	@Column(columnDefinition = "text")
	private String inputSnapshotJson;

	@Column(length = 500)
	private String errorMessage;

	@Column(nullable = false, updatable = false)
	private Instant createdAt;

	@Column
	private Instant completedAt;

	@Builder
	private AiReport(
			LocalDate reportDate,
			ReportType reportType,
			ReportStatus status,
			String modelName,
			ReportDataSource marketDataSource,
			Instant createdAt
	) {
		this.reportDate = reportDate;
		this.reportType = reportType;
		this.status = status;
		this.modelName = modelName;
		this.marketDataSource = marketDataSource;
		this.createdAt = createdAt;
	}

	public void complete(
			String resolvedModelName,
			ReportDataSource dataSource,
			String headline,
			String contentJson,
			String inputSnapshotJson,
			Instant completedAt
	) {
		if (resolvedModelName != null && !resolvedModelName.isBlank()) {
			this.modelName = resolvedModelName;
		}
		this.marketDataSource = dataSource;
		this.status = ReportStatus.READY;
		this.headline = headline;
		this.contentJson = contentJson;
		this.inputSnapshotJson = inputSnapshotJson;
		this.errorMessage = null;
		this.completedAt = completedAt;
	}

	public void fail(String errorMessage, Instant completedAt) {
		this.status = ReportStatus.FAILED;
		this.errorMessage = errorMessage != null && errorMessage.length() > 500
				? errorMessage.substring(0, 500)
				: errorMessage;
		this.completedAt = completedAt;
	}
}
