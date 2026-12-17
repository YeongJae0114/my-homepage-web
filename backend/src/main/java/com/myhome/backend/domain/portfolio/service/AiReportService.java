package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportDetailResponse;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportPageResponse;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportSummaryResponse;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import java.time.LocalDate;
import java.util.List;

public interface AiReportService {

	List<AiReportSummaryResponse> getReports();

	AiReportPageResponse getReportsPage(String category, LocalDate fromDate, LocalDate toDate, int page, int size);

	AiReportDetailResponse getReport(Long id);

	/** Creates a GENERATING report immediately (202 Accepted) and completes it asynchronously. */
	AiReportDetailResponse startReportGeneration(ReportType reportType, boolean notifyDiscord);

	void deleteReport(Long id);

	/** Scheduled 07:45 KST weekday morning commute US/KR market & holdings briefing. */
	void generateScheduledMorningBrief();

	/** Scheduled 16:05 KST daily market-close coaching brief. */
	void generateScheduledDailyBrief();

	/** Scheduled Saturday 10:00 KST weekly coaching letter. */
	void generateScheduledWeeklyReport();
}
