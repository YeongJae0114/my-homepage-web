package com.myhome.backend.domain.portfolio.client;

import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.entity.NotificationLog;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.Channel;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.DeliveryStatus;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.EventType;
import com.myhome.backend.domain.portfolio.repository.NotificationLogRepository;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Sends mobile push notifications via Discord Webhook Embeds.
 * Enforces Discord character limits, quiet hours (22:00-08:00 KST unless bypassed),
 * redacts webhook tokens from errors, and logs every delivery attempt independently.
 */
@Slf4j
@Component
public class DiscordNotificationSender {

	public static final int COLOR_GAIN_RED = 0xF43F5E;
	public static final int COLOR_LOSS_BLUE = 0x38BDF8;
	public static final int COLOR_WARNING_AMBER = 0xF59E0B;
	public static final int COLOR_REPORT_EMERALD = 0x34D399;
	public static final int COLOR_MORNING_CYAN = 0x22D3EE;

	private static final ZoneId SEOUL_ZONE = ZoneId.of("Asia/Seoul");
	private static final LocalTime QUIET_START = LocalTime.of(22, 0);
	private static final LocalTime QUIET_END = LocalTime.of(7, 0);
	private static final int MAX_TITLE = 256;
	private static final int MAX_DESCRIPTION = 3800;
	private static final int MAX_FIELD_NAME = 256;
	private static final int MAX_FIELD_VALUE = 1000;
	private static final int MAX_FIELDS = 20;

	private final PortfolioProperties.Discord properties;
	private final RestClient restClient;
	private final NotificationLogRepository logRepository;
	private final IntegrationStatus integrationStatus;
	private final Clock clock;

	@Autowired
	public DiscordNotificationSender(
			PortfolioProperties properties,
			NotificationLogRepository logRepository,
			IntegrationStatus integrationStatus
	) {
		this(properties.effectiveDiscord(),
				RestClient.builder().requestFactory(timeouts(properties.effectiveRequestTimeout())).build(),
				logRepository, integrationStatus, Clock.systemUTC());
	}

	public DiscordNotificationSender(
			PortfolioProperties.Discord properties,
			RestClient restClient,
			NotificationLogRepository logRepository,
			IntegrationStatus integrationStatus,
			Clock clock
	) {
		this.properties = properties;
		this.restClient = restClient;
		this.logRepository = logRepository;
		this.integrationStatus = integrationStatus;
		this.clock = clock;
	}

	public boolean isConfigured() {
		return properties.configured();
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public NotificationLog send(DiscordEmbedMessage message, boolean bypassQuietHours) {
		Instant now = clock.instant();
		if (!isConfigured()) {
			return saveLog(message, DeliveryStatus.SUPPRESSED, "Discord Webhook 미설정", now);
		}
		if (!bypassQuietHours && properties.isQuietHoursEnabled() && isQuietHours(now)) {
			integrationStatus.record(IntegrationStatus.DISCORD, true, "방해금지 시간(22:00~07:00) 발송 보류");
			return saveLog(message, DeliveryStatus.SUPPRESSED, "방해금지 시간(22:00~07:00 KST) 억제", now);
		}

		Map<String, Object> payload = buildPayload(message, now);
		try {
			restClient.post()
					.uri(URI.create(properties.webhookUrl().trim()))
					.contentType(MediaType.APPLICATION_JSON)
					.body(payload)
					.retrieve()
					.toBodilessEntity();
			integrationStatus.record(IntegrationStatus.DISCORD, true, "발송 성공: " + clip(message.title(), 40));
			return saveLog(message, DeliveryStatus.SENT, null, now);
		} catch (RuntimeException exception) {
			String safeReason = redactWebhook(exception.getMessage());
			log.warn("Discord webhook send failed: {}", safeReason);
			integrationStatus.record(IntegrationStatus.DISCORD, true, "발송 실패: " + clip(safeReason, 80));
			return saveLog(message, DeliveryStatus.FAILED, safeReason, now);
		}
	}

	Map<String, Object> buildPayload(DiscordEmbedMessage message, Instant now) {
		Map<String, Object> embed = new LinkedHashMap<>();
		embed.put("title", clip(message.title(), MAX_TITLE));
		if (StringUtils.hasText(message.description())) {
			embed.put("description", clip(message.description(), MAX_DESCRIPTION));
		}
		if (StringUtils.hasText(properties.publicPortfolioUrl())) {
			String portfolioUrl = properties.publicPortfolioUrl().trim();
			if (message.reportId() != null && (message.eventType() == EventType.MORNING_BRIEF || message.eventType() == EventType.DAILY_BRIEF)) {
				portfolioUrl = UriComponentsBuilder.fromUriString(portfolioUrl)
						.replaceQueryParam("briefing", message.reportId()).build().toUriString();
			}
			embed.put("url", portfolioUrl);
		}
		embed.put("color", message.color());
		embed.put("timestamp", now.toString());
		embed.put("footer", Map.of("text", "My Portfolio · KST 기준"));

		if (message.fields() != null && !message.fields().isEmpty()) {
			int remainingBudget = 5500 - lengthOf(embed.get("title")) - lengthOf(embed.get("description"));
			List<Map<String, Object>> fields = new ArrayList<>();
			for (int i = 0; i < Math.min(message.fields().size(), MAX_FIELDS); i++) {
				EmbedField field = message.fields().get(i);
				String name = clip(StringUtils.hasText(field.name()) ? field.name() : "•", MAX_FIELD_NAME);
				String value = clip(StringUtils.hasText(field.value()) ? field.value() : "—", MAX_FIELD_VALUE);
				if (remainingBudget - name.length() - value.length() < 0) {
					break;
				}
				remainingBudget -= (name.length() + value.length());
				fields.add(Map.of("name", name, "value", value, "inline", field.inline()));
			}
			if (!fields.isEmpty()) {
				embed.put("fields", fields);
			}
		}

		return Map.of("embeds", List.of(embed));
	}

	static boolean isQuietHours(Instant instant) {
		LocalTime time = ZonedDateTime.ofInstant(instant, SEOUL_ZONE).toLocalTime();
		return !time.isBefore(QUIET_START) || time.isBefore(QUIET_END);
	}

	static String redactWebhook(String text) {
		if (text == null) {
			return "알 수 없는 오류";
		}
		return text.replaceAll("https?://(?:ptb\\.|canary\\.)?discord(?:app)?\\.com/api/webhooks/[^\\s\"']+",
				"https://discord.com/api/webhooks/***");
	}

	private NotificationLog saveLog(DiscordEmbedMessage message, DeliveryStatus status, String error, Instant now) {
		NotificationLog entry = NotificationLog.builder()
				.channel(Channel.DISCORD)
				.eventType(message.eventType())
				.alertRuleId(message.alertRuleId())
				.reportId(message.reportId())
				.title(message.title())
				.bodyPreview(message.description())
				.status(status)
				.errorMessage(error)
				.sentAt(now)
				.build();
		return logRepository.save(entry);
	}

	private static String clip(String value, int max) {
		if (value == null || value.length() <= max) {
			return value;
		}
		return value.substring(0, max - 1) + "…";
	}

	private static int lengthOf(Object value) {
		return value == null ? 0 : value.toString().length();
	}

	private static SimpleClientHttpRequestFactory timeouts(Duration timeout) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(timeout);
		factory.setReadTimeout(timeout);
		return factory;
	}

	public record EmbedField(String name, String value, boolean inline) {
	}

	public record DiscordEmbedMessage(
			EventType eventType,
			Long alertRuleId,
			Long reportId,
			String title,
			String description,
			int color,
			List<EmbedField> fields
	) {
	}
}
