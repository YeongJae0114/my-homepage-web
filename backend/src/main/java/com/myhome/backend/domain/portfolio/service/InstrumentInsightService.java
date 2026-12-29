package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.NavigableMap;

public interface InstrumentInsightService {

	default InstrumentInsightResponse getInsight(Long instrumentId) {
		return getInsight(instrumentId, "3M");
	}

	InstrumentInsightResponse getInsight(Long instrumentId, String range);

	/** The same with prices and figures asked for again now, not up to an hour old. */
	InstrumentInsightResponse getFreshInsight(Long instrumentId);

	/** The index fund a stock is compared with, or null when there is no fair one. */
	record IndexHistory(String label, NavigableMap<LocalDate, BigDecimal> closes) {
	}

	IndexHistory indexHistory(Instrument instrument, LocalDate from);

	/** Daily closes from a little before the date until today; empty when the broker has none. */
	NavigableMap<LocalDate, BigDecimal> closes(Market market, String symbol, LocalDate from);
}
