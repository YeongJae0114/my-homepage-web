package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.AlertDtos.AlertRuleRequest;
import com.myhome.backend.domain.portfolio.dto.AlertDtos.AlertRuleResponse;
import com.myhome.backend.domain.portfolio.dto.AlertDtos.NotificationLogResponse;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import java.math.BigDecimal;
import java.util.List;

public interface AlertService {

	List<AlertRuleResponse> getRules();

	AlertRuleResponse createRule(AlertRuleRequest request);

	AlertRuleResponse updateRule(Long id, AlertRuleRequest request);

	void deleteRule(Long id);

	List<NotificationLogResponse> getLogs();

	NotificationLogResponse sendTestNotification();

	/** Evaluates active rules against freshly collected quotes and sends at most one batched Discord alert. */
	void evaluateQuotes(List<QuotedInstrument> quotes);

	record QuotedInstrument(Instrument instrument, BigDecimal price, BigDecimal dailyChangePct) {
	}
}
