package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.DashboardDtos.DashboardResponse;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.PeriodAttribution;
import java.time.LocalDate;

public interface DashboardService {

	/** range: 1M, 3M, 6M, 1Y or ALL (history window only; returns are always since inception). */
	default DashboardResponse getDashboard(String range) {
		return getDashboard(range, "1D");
	}

	/** period: 1D, 1W, 1M, 1Y (attribution & holding period change window). */
	DashboardResponse getDashboard(String range, String period);

	/** Lightweight period attribution for historical navigation (asOf defaults to today). */
	PeriodAttribution getAttribution(String period, LocalDate asOf);
}
