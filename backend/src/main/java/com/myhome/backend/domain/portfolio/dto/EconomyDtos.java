package com.myhome.backend.domain.portfolio.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

public final class EconomyDtos {

	private EconomyDtos() {
	}

	/** nextRateDecision is when the Fed next announces its rate; null when its calendar could not be read. */
	public record EconomyResponse(List<Indicator> indicators, List<Release> releases, Instant nextRateDecision) {
	}

	/**
	 * value is null when it could not be read; previous and yearAgo also when the agency has none. date is the day the
	 * figure is about, or the first day of its month when monthly. meaning says in one line what the figure is.
	 * history is the past year, oldest first.
	 */
	public record Indicator(String name, String unit, String meaning, boolean monthly, BigDecimal value, BigDecimal previous,
			BigDecimal yearAgo, LocalDate date, List<Point> history) {
	}

	public record Point(LocalDate date, BigDecimal value) {
	}

	/** Next announcement, New York date. */
	public record Release(String name, LocalDate date) {
	}

	/** AI's plain words about figures the server filled in. */
	public record Commentary(String summary, List<Comment> comments, OffsetDateTime writtenAt) {
	}

	public record Comment(String label, String value, String comment) {
	}
}
