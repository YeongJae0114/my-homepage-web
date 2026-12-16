package com.myhome.backend.domain.portfolio.dto;

import com.myhome.backend.domain.portfolio.entity.AlertRule;
import com.myhome.backend.domain.portfolio.entity.AlertRule.RuleType;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.NotificationLog;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.Channel;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.DeliveryStatus;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.EventType;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneId;

public final class AlertDtos {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	private AlertDtos() {
	}

	public record AlertRuleRequest(
			Long instrumentId,
			@NotNull RuleType ruleType,
			@NotNull BigDecimal thresholdValue,
			Boolean oneShot,
			@Min(0) @Max(10080) Integer cooldownMinutes,
			Boolean enabled,
			@Size(max = 200) String memo
	) {
	}

	public record AlertRuleResponse(
			Long id,
			Long instrumentId,
			String instrumentSymbol,
			String instrumentName,
			RuleType ruleType,
			BigDecimal thresholdValue,
			boolean oneShot,
			int cooldownMinutes,
			boolean enabled,
			OffsetDateTime lastTriggeredAt,
			String memo
	) {
		public static AlertRuleResponse from(AlertRule rule, Instrument instrument) {
			return new AlertRuleResponse(
					rule.getId(),
					rule.getInstrumentId(),
					instrument == null ? null : instrument.getSymbol(),
					instrument == null ? null : instrument.getName(),
					rule.getRuleType(),
					PortfolioNumbers.plain(rule.getThresholdValue()),
					rule.isOneShot(),
					rule.getCooldownMinutes(),
					rule.isEnabled(),
					rule.getLastTriggeredAt() == null ? null : OffsetDateTime.ofInstant(rule.getLastTriggeredAt(), SEOUL),
					rule.getMemo());
		}
	}

	public record NotificationLogResponse(
			Long id,
			Channel channel,
			EventType eventType,
			Long alertRuleId,
			Long reportId,
			String title,
			String bodyPreview,
			DeliveryStatus status,
			String errorMessage,
			OffsetDateTime sentAt
	) {
		public static NotificationLogResponse from(NotificationLog log) {
			return new NotificationLogResponse(
					log.getId(),
					log.getChannel(),
					log.getEventType(),
					log.getAlertRuleId(),
					log.getReportId(),
					log.getTitle(),
					log.getBodyPreview(),
					log.getStatus(),
					log.getErrorMessage(),
					log.getSentAt() == null ? null : OffsetDateTime.ofInstant(log.getSentAt(), SEOUL));
		}
	}
}
