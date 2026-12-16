package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportDetailResponse;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportSummaryResponse;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import java.util.List;

public interface AiReportService {

	List<AiReportSummaryResponse> getReports();

	AiReportDetailResponse getReport(Long id);

	/** Creates a GENERATING report immediately (202 Accepted) and completes it asynchronously. */
	AiReportDetailResponse startReportGeneration(ReportType reportType, boolean notifyDiscord);

	void deleteReport(Long id);

	/** Scheduled daily market-close brief (skips when unconfigured, holiday, or empty portfolio). */
	void generateScheduledDailyBrief();

	/** Scheduled weekly deep report (skips when unconfigured or empty portfolio). */
	void generateScheduledWeeklyReport();
}
