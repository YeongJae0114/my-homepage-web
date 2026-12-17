package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;

public interface InstrumentInsightService {

	default InstrumentInsightResponse getInsight(Long instrumentId) {
		return getInsight(instrumentId, "3M");
	}

	InstrumentInsightResponse getInsight(Long instrumentId, String range);
}
