package com.myhome.backend.domain.portfolio.client;

import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.entity.NotificationLog;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.Channel;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.DeliveryStatus;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.EventType;
import com.myhome.backend.domain.portfolio.repository.NotificationLogRepository;
import com.myhome.backend.domain.portfolio.service.PortfolioMarketCalendar;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Sends mobile push notifications via Discord Webhook Embeds.
 * Enforces Discord character limits, quiet hours (00:00-07:00 KST, to 09:30 on weekends, unless bypassed),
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
	/** From midnight, so that the US open (22:30 or 23:30 in Seoul) still gets through. */
	private static final LocalTime QUIET_END = LocalTime.of(7, 0);
	private static final LocalTime QUIET_END_WEEKEND = LocalTime.of(9, 30);
	private static final int MAX_TITLE = 256;
	private static final int MAX_DESCRIPTION = 3800;
	private static final int MAX_FIELD_NAME = 256;
	private static final int MAX_FIELD_VALUE = 1000;
	private static final int MAX_FIELDS = 20;
	/** Discord allows 6,000 characters per message; the rest is room for the footer and the part number. */
	private static final int MAX_EMBED = 5500;
	private static final int MAX_ATTEMPTS = 3;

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

	/** True while an ordinary message would be suppressed, so callers can keep it for the morning instead. */
	public boolean isQuietNow() {
		return properties.isQuietHoursEnabled() && isQuietHours(clock.instant());
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public NotificationLog send(DiscordEmbedMessage message, boolean bypassQuietHours) {
		Instant now = clock.instant();
		if (!isConfigured()) {
			return saveLog(message, DeliveryStatus.SUPPRESSED, "Discord Webhook 미설정", now);
		}
		if (!bypassQuietHours && isQuietNow()) {
			integrationStatus.record(IntegrationStatus.DISCORD, true, "방해금지 시간 발송 보류");
			return saveLog(message, DeliveryStatus.SUPPRESSED, "방해금지 시간 억제", now);
		}

		try {
			List<Map<String, Object>> payloads = buildPayloads(message, now);
			webhooks(message).forEach(webhook -> payloads.forEach(payload -> post(webhook, payload)));
			integrationStatus.record(IntegrationStatus.DISCORD, true, "발송 성공: " + clip(message.title(), 40));
			return saveLog(message, DeliveryStatus.SENT, null, now);
		} catch (RuntimeException exception) {
			String safeReason = redactWebhook(exception.getMessage());
			log.warn("Discord webhook send failed: {}", safeReason);
			integrationStatus.record(IntegrationStatus.DISCORD, true, "발송 실패: " + clip(safeReason, 80));
			return saveLog(message, DeliveryStatus.FAILED, safeReason, now);
		}
	}

	/** A test goes to every channel, so the owner sees that each one is connected. */
	private Set<String> webhooks(DiscordEmbedMessage message) {
		String main = properties.webhookUrl().trim();
		return switch (message.eventType()) {
			case TEST -> new LinkedHashSet<>(List.of(main, properties.marketWebhook(), properties.eventWebhook()));
			case STOCK_SCHEDULE, STOCK_FILING -> Set.of(properties.eventWebhook());
			default -> Set.of(message.marketResearch() ? properties.marketWebhook() : main);
		};
	}

	/** A report is several messages in a row, which can hit Discord's rate limit: wait as long as it asks, then go on. */
	private void post(String webhook, Map<String, Object> payload) {
		for (int attempt = 1; ; attempt++) {
			try {
				restClient.post()
						.uri(URI.create(webhook))
						.contentType(MediaType.APPLICATION_JSON)
						.body(payload)
						.retrieve()
						.toBodilessEntity();
				return;
			} catch (HttpClientErrorException.TooManyRequests exception) {
				if (attempt == MAX_ATTEMPTS) {
					throw exception;
				}
				pause(exception.getResponseHeaders());
			}
		}
	}

	private static void pause(HttpHeaders headers) {
		double seconds = 1;
		try {
			seconds = Double.parseDouble(headers.getFirst(HttpHeaders.RETRY_AFTER));
		} catch (RuntimeException ignored) {
			// No usable header: wait one second.
		}
		try {
			Thread.sleep((long) (Math.max(0, Math.min(seconds, 10)) * 1000));
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Discord 발송이 중단되었습니다", exception);
		}
	}

	/** One payload, or several titled "(1/2)", "(2/2)" when the fields do not fit in one Discord message. */
	List<Map<String, Object>> buildPayloads(DiscordEmbedMessage message, Instant now) {
		int budget = MAX_EMBED - lengthOf(clip(message.title(), MAX_TITLE)) - lengthOf(clip(message.description(), MAX_DESCRIPTION));
		List<EmbedField> page = new ArrayList<>();
		List<List<EmbedField>> pages = new ArrayList<>(List.of(page));
		int used = 0;
		for (EmbedField field : message.fields() == null ? List.<EmbedField>of() : message.fields()) {
			String name = clip(StringUtils.hasText(field.name()) ? field.name() : "•", MAX_FIELD_NAME);
			String value = clip(StringUtils.hasText(field.value()) ? field.value() : "—", MAX_FIELD_VALUE);
			int length = name.length() + value.length();
			if (page.size() == MAX_FIELDS || used + length > budget) {
				page = new ArrayList<>();
				pages.add(page);
				used = 0;
			}
			page.add(new EmbedField(name, value, field.inline()));
			used += length;
		}
		List<Map<String, Object>> payloads = new ArrayList<>();
		for (int i = 0; i < pages.size(); i++) {
			String part = pages.size() == 1 ? "" : " (%d/%d)".formatted(i + 1, pages.size());
			payloads.add(buildPayload(message, part, i == 0, pages.get(i), now));
		}
		return payloads;
	}

	private Map<String, Object> buildPayload(
			DiscordEmbedMessage message, String part, boolean first, List<EmbedField> fields, Instant now) {
		Map<String, Object> embed = new LinkedHashMap<>();
		embed.put("title", clip(message.title(), MAX_TITLE - part.length()) + part);
		if (first && StringUtils.hasText(message.description())) {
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

		if (!fields.isEmpty()) {
			embed.put("fields", fields.stream()
					.map(field -> Map.of("name", field.name(), "value", field.value(), "inline", field.inline()))
					.toList());
		}

		return Map.of("embeds", List.of(embed));
	}

	static boolean isQuietHours(Instant instant) {
		ZonedDateTime seoul = ZonedDateTime.ofInstant(instant, SEOUL_ZONE);
		return seoul.toLocalTime().isBefore(PortfolioMarketCalendar.isWeekend(seoul.toLocalDate()) ? QUIET_END_WEEKEND : QUIET_END);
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
			List<EmbedField> fields,
			/** True for the market half of a report, which may have a channel of its own. */
			boolean marketResearch
	) {
		public DiscordEmbedMessage(EventType eventType, Long alertRuleId, Long reportId, String title,
				String description, int color, List<EmbedField> fields) {
			this(eventType, alertRuleId, reportId, title, description, color, fields, false);
		}
	}
}
