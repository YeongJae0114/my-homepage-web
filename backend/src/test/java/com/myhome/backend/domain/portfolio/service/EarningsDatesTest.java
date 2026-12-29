package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhome.backend.domain.portfolio.client.SecClient.SecFiling;
import com.myhome.backend.domain.portfolio.entity.StockEvent.Status;
import com.myhome.backend.domain.portfolio.entity.StockFiling.Level;
import com.myhome.backend.domain.portfolio.service.EarningsDates.NextDate;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class EarningsDatesTest {

	private static final LocalDate TODAY = LocalDate.parse("2026-12-29");

	@Test
	void usesTheResultsFilingAndNotAnEarlierDeliveryCount() {
		// Tesla files its delivery count under the same item code, about three weeks before the results.
		List<SecFiling> filings = new ArrayList<>(List.of(
				filing("8-K", "2.02,9.01", "2026-01-02", null),
				filing("8-K", "2.02,9.01", "2026-01-28", null),
				filing("10-K", "", "2026-01-29", "2025-12-31"),
				filing("8-K", "2.02", "2026-10-21", null),
				filing("10-Q", "", "2026-10-22", "2026-09-30")));
		assertThat(EarningsDates.estimate(filings)).isEqualTo(LocalDate.parse("2027-01-27"));

		filings.add(filing("8-K", "2.02,9.01", "2027-01-02", null));
		assertThat(EarningsDates.estimate(filings)).isEqualTo(LocalDate.parse("2027-01-27"));

		// Results out, annual report still missing: look at the quarter after, if last year has it.
		filings.add(filing("8-K", "2.02,9.01", "2027-01-26", null));
		assertThat(EarningsDates.estimate(filings)).isNull();
		filings.add(filing("8-K", "2.02", "2026-04-22", null));
		filings.add(filing("10-Q", "", "2026-04-23", "2026-03-31"));
		assertThat(EarningsDates.estimate(filings)).isEqualTo(LocalDate.parse("2027-04-21"));
	}

	@Test
	void saysHowSureItIs() {
		LocalDate history = LocalDate.parse("2027-02-24");
		assertThat(EarningsDates.combine(TODAY, LocalDate.parse("2027-02-23"), history, null))
				.returns(Status.CONFIRMED, NextDate::status).returns(LocalDate.parse("2027-02-23"), NextDate::from);
		assertThat(EarningsDates.combine(TODAY, null, history, LocalDate.parse("2027-02-25")))
				.returns(Status.LIKELY, NextDate::status).returns(LocalDate.parse("2027-02-25"), NextDate::from);
		assertThat(EarningsDates.combine(TODAY, null, history, LocalDate.parse("2027-03-03")))
				.returns(Status.ESTIMATED, NextDate::status).returns(history, NextDate::from).returns(LocalDate.parse("2027-03-03"), NextDate::to);
		assertThat(EarningsDates.combine(TODAY, null, history, null))
				.returns(Status.ESTIMATED, NextDate::status).returns(LocalDate.parse("2027-02-17"), NextDate::from);
		// A calendar that is a quarter off is ignored, and so is one that only knows the past.
		assertThat(EarningsDates.combine(TODAY, null, history, LocalDate.parse("2027-05-26")).from()).isEqualTo("2027-02-17");
		assertThat(EarningsDates.combine(TODAY, null, null, LocalDate.parse("2026-11-17"))).isNull();
	}

	@Test
	void ranksFilingsByTheirMostSeriousItem() {
		assertThat(FilingRules.classify("8-K", "2.02,4.02,9.01")).returns(Level.URGENT, FilingRules.Rule::level)
				.returns("과거 재무제표를 믿을 수 없다고 공시", FilingRules.Rule::title);
		assertThat(FilingRules.classify("8-K", "5.02,8.01").title()).isEqualTo("임원·이사 변경, 회사가 알리는 주요 사건");
		assertThat(FilingRules.classify("8-K", "7.01,9.01").level()).isEqualTo(Level.REFERENCE);
		assertThat(FilingRules.classify("NT 10-Q", "").level()).isEqualTo(Level.IMPORTANT);
		assertThat(FilingRules.classify("4", "").level()).isEqualTo(Level.REFERENCE);
	}

	static SecFiling filing(String form, String items, String filedOn, String reportDate) {
		return new SecFiling(form + "-" + filedOn, form, items, Instant.parse(filedOn + "T21:05:00Z"),
				reportDate == null ? null : LocalDate.parse(reportDate), "doc.htm");
	}
}
