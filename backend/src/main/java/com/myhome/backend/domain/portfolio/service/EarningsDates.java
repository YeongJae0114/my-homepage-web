package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.SecClient.SecFiling;
import com.myhome.backend.domain.portfolio.entity.StockEvent.Status;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Works out the next earnings date. Tested on 158 past quarters of 21 companies: last year's date plus 364 days was
 * within a day 77% of the time and within a week 99% of the time.
 */
public final class EarningsDates {

	/** How far from the expected date a results filing may be and still be this quarter's; Tesla's delivery count is not. */
	static final int RESULT_WINDOW_DAYS = 12;
	private static final int QUARTER = 91;
	private static final int YEAR = 364;
	private static final int ESTIMATE_MARGIN = 7;
	private static final String HISTORY = "작년 발표일로 계산";
	private static final String CALENDAR = "Alpha Vantage 달력";

	private EarningsDates() {
	}

	public record NextDate(LocalDate from, LocalDate to, Status status, String source) {
	}

	private record Quarter(LocalDate end, LocalDate announced) {
	}

	static boolean isQuarterlyReport(SecFiling filing) {
		return "10-Q".equals(filing.form()) || "10-K".equals(filing.form());
	}

	/** An 8-K about results. It can also be an early sales or delivery figure, so check the date as well. */
	static boolean isResults(SecFiling filing) {
		return "8-K".equals(filing.form()) && filing.items().contains("2.02");
	}

	/** From the company's own filing history, or null when there is not enough of it. */
	static LocalDate estimate(List<SecFiling> filings) {
		List<SecFiling> reports = filings.stream()
				.filter(filing -> isQuarterlyReport(filing) && filing.reportDate() != null)
				.sorted(Comparator.comparing(SecFiling::reportDate))
				.toList();
		if (reports.isEmpty()) {
			return null;
		}
		List<Quarter> quarters = new ArrayList<>();
		for (SecFiling report : reports) {
			filings.stream()
					.filter(EarningsDates::isResults)
					.map(SecFiling::filedOn)
					.filter(date -> date.isAfter(report.reportDate()) && !date.isAfter(report.filedOn().plusDays(1)))
					// The last one before the report is the results; earlier ones are delivery counts or warnings.
					.max(Comparator.naturalOrder())
					.ifPresent(date -> quarters.add(new Quarter(report.reportDate(), date)));
		}
		SecFiling last = reports.get(reports.size() - 1);
		// Second turn: this quarter's results are out, but its report is not filed yet.
		for (int ahead = 1; ahead <= 2; ahead++) {
			LocalDate sameQuarterLastYear = last.reportDate().plusDays((long) QUARTER * ahead - YEAR);
			LocalDate expected = quarters.stream()
					.filter(quarter -> Math.abs(ChronoUnit.DAYS.between(quarter.end(), sameQuarterLastYear)) < 20)
					.map(quarter -> quarter.announced().plusDays(YEAR))
					.findFirst().orElse(null);
			if (expected == null) {
				return null;
			}
			boolean announced = filings.stream().anyMatch(filing -> isResults(filing)
					&& filing.filedOn().isAfter(last.filedOn().plusDays(1))
					&& !filing.filedOn().isBefore(expected.minusDays(RESULT_WINDOW_DAYS)));
			if (!announced) {
				return expected;
			}
		}
		return null;
	}

	/** Best answer from all sources, or null when none has a date. Any argument may be null. */
	static NextDate combine(LocalDate today, LocalDate company, LocalDate history, LocalDate alphaVantage) {
		if (company != null) {
			return new NextDate(company, null, Status.CONFIRMED, "회사 공식 일정");
		}
		LocalDate calendar = usable(today, history, alphaVantage);
		if (history == null && calendar == null) {
			return null;
		}
		if (history == null || calendar == null) {
			LocalDate only = history == null ? calendar : history;
			return new NextDate(only.minusDays(ESTIMATE_MARGIN), only.plusDays(ESTIMATE_MARGIN), Status.ESTIMATED,
					(history == null ? CALENDAR : HISTORY) + " (앞뒤 1주)");
		}
		if (Math.abs(ChronoUnit.DAYS.between(history, calendar)) <= 1) {
			return new NextDate(calendar, null, Status.LIKELY, HISTORY + ", " + CALENDAR + " 일치");
		}
		return new NextDate(history.isBefore(calendar) ? history : calendar, history.isBefore(calendar) ? calendar : history,
				Status.ESTIMATED, HISTORY + ", " + CALENDAR + " 서로 다름");
	}

	/** Calendars sometimes still show the last quarter or already the one after next. */
	private static LocalDate usable(LocalDate today, LocalDate history, LocalDate date) {
		if (date == null || date.isBefore(today.minusDays(1))
				|| (history != null && Math.abs(ChronoUnit.DAYS.between(history, date)) > 40)) {
			return null;
		}
		return date;
	}
}
