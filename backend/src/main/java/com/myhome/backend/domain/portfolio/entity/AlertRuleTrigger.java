package com.myhome.backend.domain.portfolio.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(
		name = "portfolio_alert_rule_triggers",
		uniqueConstraints = @UniqueConstraint(
				name = "uq_portfolio_alert_rule_triggers_pair",
				columnNames = {"rule_id", "instrument_id"}
		)
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AlertRuleTrigger {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "rule_id", nullable = false)
	private Long ruleId;

	@Column(name = "instrument_id", nullable = false)
	private Long instrumentId;

	@Column(name = "last_triggered_at", nullable = false)
	private Instant lastTriggeredAt;

	public AlertRuleTrigger(Long ruleId, Long instrumentId, Instant lastTriggeredAt) {
		this.ruleId = ruleId;
		this.instrumentId = instrumentId;
		this.lastTriggeredAt = lastTriggeredAt;
	}

	public void markTriggered(Instant now) {
		this.lastTriggeredAt = now;
	}
}
