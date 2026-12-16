package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;

public interface InstrumentInsightService {

	InstrumentInsightResponse getInsight(Long instrumentId);
}
