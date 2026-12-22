package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.myhome.backend.domain.portfolio.dto.AiReportDtos.OpinionResult;
import com.myhome.backend.domain.portfolio.entity.AiReport;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.MarketDataSource;
import com.myhome.backend.domain.portfolio.entity.Price;
import com.myhome.backend.domain.portfolio.repository.AiReportRepository;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.PriceRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class OpinionReviewerTest {

	private static final LocalDate MONDAY = LocalDate.of(2026, 11, 2);

	@Test
	void comparesEachWeeklyOpinionWithLaterPricesAndSkipsUnfinishedPeriods() {
		AiReportRepository reports = mock(AiReportRepository.class);
		InstrumentRepository instruments = mock(InstrumentRepository.class);
		PriceRepository prices = mock(PriceRepository.class);
		Instrument stock = mock(Instrument.class);
		when(stock.getId()).thenReturn(1L);
		when(stock.getSymbol()).thenReturn("AAA");
		when(stock.getMarket()).thenReturn(Market.KRX);
		when(instruments.findAllByOrderByNameAsc()).thenReturn(List.of(stock));
		List<AiReport> stored = List.of(
				report(MONDAY, "양호"), report(MONDAY.plusDays(1), "양호"), report(MONDAY.plusDays(7), "주의"), report(MONDAY, "관찰"));
		when(reports.findByStatusAndReportDateGreaterThanEqualOrderByCreatedAtAsc(any(), any())).thenReturn(stored);
		when(prices.findByInstrumentIdInAndPriceDateGreaterThanEqualOrderByInstrumentIdAscPriceDateDesc(any(), any()))
				.thenReturn(List.of(price(MONDAY, "100"), price(MONDAY.plusDays(7), "110"), price(MONDAY.plusDays(14), "121")));

		assertThat(new OpinionReviewer(reports, instruments, prices).review(MONDAY.plusDays(19))).containsExactly(
				new OpinionResult(true, 1, 1, 1, new BigDecimal("10.00")),
				new OpinionResult(false, 1, 1, 0, new BigDecimal("10.00")));
	}

	private static AiReport report(LocalDate date, String stance) {
		AiReport report = mock(AiReport.class);
		when(report.getReportDate()).thenReturn(date);
		when(report.getReportType()).thenReturn(ReportType.DAILY_BRIEF);
		when(report.getContentJson()).thenReturn("""
				{"headline":"x","holdingAnalyses":[{"symbol":"AAA","name":"A","stance":"%s","summary":"","watchPoint":""}]}"""
				.formatted(stance));
		return report;
	}

	private static Price price(LocalDate date, String close) {
		Price price = new Price(1L, date);
		price.record(new BigDecimal(close), MarketDataSource.KIS, true, LocalDateTime.of(2026, 11, 2, 0, 0));
		return price;
	}
}
