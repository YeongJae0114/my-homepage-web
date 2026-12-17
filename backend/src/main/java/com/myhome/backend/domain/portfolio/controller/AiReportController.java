package com.myhome.backend.domain.portfolio.controller;

import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportDetailResponse;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportPageResponse;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportSummaryResponse;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import com.myhome.backend.domain.portfolio.service.AiReportService;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/portfolio/reports")
public class AiReportController {

	private final AiReportService reportService;

	@GetMapping
	public List<AiReportSummaryResponse> getReports() {
		return reportService.getReports();
	}

	@GetMapping("/page")
	public AiReportPageResponse getReportsPage(
			@RequestParam(defaultValue = "ALL") String category,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "10") int size
	) {
		return reportService.getReportsPage(category, fromDate, toDate, page, size);
	}

	@GetMapping("/{id}")
	public AiReportDetailResponse getReport(@PathVariable Long id) {
		return reportService.getReport(id);
	}

	@PostMapping("/generate")
	@ResponseStatus(HttpStatus.ACCEPTED)
	public AiReportDetailResponse generateReport(
			@RequestParam(defaultValue = "ON_DEMAND") ReportType type,
			@RequestParam(defaultValue = "false") boolean notifyDiscord
	) {
		return reportService.startReportGeneration(type, notifyDiscord);
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void deleteReport(@PathVariable Long id) {
		reportService.deleteReport(id);
	}
}
