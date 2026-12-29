package com.myhome.backend.domain.portfolio.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public final class EconomyDtos {

	private EconomyDtos() {
	}

	public record EconomyResponse(boolean configured, List<Indicator> indicators, List<Release> releases) {
	}

	/** value is null when it could not be read. date is the day or month the figure is about. */
	public record Indicator(String id, String name, String unit, BigDecimal value, BigDecimal previous, LocalDate date) {
	}

	/** Next announcement, New York date. */
	public record Release(String name, LocalDate date) {
	}
}
