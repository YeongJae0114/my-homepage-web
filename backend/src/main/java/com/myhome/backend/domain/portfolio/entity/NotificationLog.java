package com.myhome.backend.domain.portfolio.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "portfolio_notification_logs")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class NotificationLog {

	public enum Channel { DISCORD }

	public enum EventType {
		ALERT_RULE, STOCK_WARNING, MORNING_BRIEF, DAILY_BRIEF, WEEKLY_REPORT, ON_DEMAND_REPORT, ADVISOR_SHARE, SYSTEM_ERROR, TEST,
		STOCK_SCHEDULE, STOCK_FILING, STOCK_MOVE
	}

	public enum DeliveryStatus { SENT, FAILED, SUPPRESSED }

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private Channel channel;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 30)
	private EventType eventType;

	@Column
	private Long alertRuleId;

	@Column
	private Long reportId;

	@Column(nullable = false, length = 256)
	private String title;

	@Column(length = 1000)
	private String bodyPreview;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private DeliveryStatus status;

	@Column(length = 500)
	private String errorMessage;

	@Column(nullable = false, updatable = false)
	private Instant sentAt;

	@Builder
	private NotificationLog(
			Channel channel,
			EventType eventType,
			Long alertRuleId,
			Long reportId,
			String title,
			String bodyPreview,
			DeliveryStatus status,
			String errorMessage,
			Instant sentAt
	) {
		this.channel = channel;
		this.eventType = eventType;
		this.alertRuleId = alertRuleId;
		this.reportId = reportId;
		this.title = clip(title, 256);
		this.bodyPreview = clip(bodyPreview, 1000);
		this.status = status;
		this.errorMessage = clip(errorMessage, 500);
		this.sentAt = sentAt;
	}

	/** An alert held during quiet hours has gone out with the morning message. */
	public void markDelivered() {
		this.status = DeliveryStatus.SENT;
		this.errorMessage = null;
	}

	private static String clip(String text, int max) {
		if (text == null || text.length() <= max) {
			return text;
		}
		return text.substring(0, max - 1) + "…";
	}
}
