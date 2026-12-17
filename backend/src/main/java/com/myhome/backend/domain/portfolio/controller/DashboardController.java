package com.myhome.backend.domain.portfolio.controller;

import com.myhome.backend.domain.portfolio.dto.DashboardDtos.DashboardResponse;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.PeriodAttribution;
import com.myhome.backend.domain.portfolio.service.DashboardService;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Owner-only: the whole dashboard in one call, plus lightweight historical attribution lookup. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/portfolio/dashboard")
public class DashboardController {

	private final DashboardService dashboardService;

	@GetMapping
	public DashboardResponse getDashboard(
			@RequestParam(defaultValue = "1Y") String range,
			@RequestParam(defaultValue = "1D") String period
	) {
		return dashboardService.getDashboard(range, period);
	}

	@GetMapping("/attribution")
	public PeriodAttribution getAttribution(
			@RequestParam(defaultValue = "1D") String period,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf
	) {
		return dashboardService.getAttribution(period, asOf);
	}
}
