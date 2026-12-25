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

	/**
	 * Evaluates active rules against freshly collected quotes and sends at most one batched Discord alert.
	 * During quiet hours the hits are kept for {@link #sendHeldAlerts()} instead.
	 */
	void evaluateQuotes(List<QuotedInstrument> quotes);

	/** Sends the alerts held overnight as one message. Does nothing when there are none, so it is safe to repeat. */
	void sendHeldAlerts();

	/** Reports one scheduled price collection; repeated total failures and the recovery are announced once each. */
	void trackCollection(String market, boolean failed, String reason);

	record QuotedInstrument(Instrument instrument, BigDecimal price, BigDecimal dailyChangePct) {
	}
}
