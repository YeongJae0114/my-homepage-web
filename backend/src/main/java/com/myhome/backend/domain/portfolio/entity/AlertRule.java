package com.myhome.backend.domain.portfolio.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "portfolio_alert_rules")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AlertRule {

	public enum RuleType {
		PRICE_ABOVE,
		PRICE_BELOW,
		DAILY_CHANGE_PCT,
		RETURN_RATE_ABOVE,
		RETURN_RATE_BELOW
	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column
	private Long instrumentId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 30)
	private RuleType ruleType;

	@Column(nullable = false, precision = 19, scale = 4)
	private BigDecimal thresholdValue;

	@Column(nullable = false)
	private boolean oneShot;

	@Column(nullable = false)
	private int cooldownMinutes;

	@Column(nullable = false)
	private boolean enabled;

	@Column
	private Instant lastTriggeredAt;

	@Column(length = 200)
	private String memo;

	@Column(nullable = false, updatable = false)
	private Instant createdAt;

	@Column(nullable = false)
	private Instant updatedAt;

	@Builder
	private AlertRule(
			Long instrumentId,
			RuleType ruleType,
			BigDecimal thresholdValue,
			boolean oneShot,
			int cooldownMinutes,
			boolean enabled,
			String memo,
			Instant createdAt,
			Instant updatedAt
	) {
		this.instrumentId = instrumentId;
		this.ruleType = ruleType;
		this.thresholdValue = thresholdValue;
		this.oneShot = oneShot;
		this.cooldownMinutes = cooldownMinutes;
		this.enabled = enabled;
		this.memo = memo;
		this.createdAt = createdAt;
		this.updatedAt = updatedAt;
	}

	public void update(
			Long instrumentId,
			RuleType ruleType,
			BigDecimal thresholdValue,
			boolean oneShot,
			int cooldownMinutes,
			boolean enabled,
			String memo,
			Instant now
	) {
		this.instrumentId = instrumentId;
		this.ruleType = ruleType;
		this.thresholdValue = thresholdValue;
		this.oneShot = oneShot;
		this.cooldownMinutes = cooldownMinutes;
		this.enabled = enabled;
		this.memo = memo;
		this.updatedAt = now;
	}

	public void markTriggered(Instant now) {
		this.lastTriggeredAt = now;
		this.updatedAt = now;
		if (this.oneShot) {
			this.enabled = false;
		}
	}
}
