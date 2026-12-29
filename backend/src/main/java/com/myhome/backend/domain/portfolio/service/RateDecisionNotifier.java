package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.EmbedField;
import com.myhome.backend.domain.portfolio.client.FomcCalendar;
import com.myhome.backend.domain.portfolio.client.UsEconomyClient;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.DeliveryStatus;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.EventType;
import com.myhome.backend.domain.portfolio.repository.NotificationLogRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Tells the owner when the Fed is about to announce its rate. */
@Service
public class RateDecisionNotifier {

	private static final Set<String> SHOWN = Set.of(UsEconomyClient.TARGET_NAME, UsEconomyClient.TEN_YEARS_NAME, UsEconomyClient.PRICES_NAME);

	private final FomcCalendar calendar;
	private final UsEconomyClient economyClient;
	private final DiscordNotificationSender discordSender;
	private final NotificationLogRepository logRepository;
	private final Clock clock;

	@Autowired
	public RateDecisionNotifier(FomcCalendar calendar, UsEconomyClient economyClient, DiscordNotificationSender discordSender,
			NotificationLogRepository logRepository) {
		this(calendar, economyClient, discordSender, logRepository, Clock.systemUTC());
	}

	RateDecisionNotifier(FomcCalendar calendar, UsEconomyClient economyClient, DiscordNotificationSender discordSender,
			NotificationLogRepository logRepository, Clock clock) {
		this.calendar = calendar;
		this.economyClient = economyClient;
		this.discordSender = discordSender;
		this.logRepository = logRepository;
		this.clock = clock;
	}

	/** Sends only when the decision is that many days away in Seoul, and never the same message twice. */
	public void remind(int daysBefore) {
		if (!discordSender.isConfigured() || discordSender.isQuietNow()) {
			return;
		}
		Instant next = calendar.next();
		if (next == null) {
			return;
		}
		Instant now = clock.instant();
		// 14:00 in New York is 03:00 or 04:00 the next day in Seoul.
		ZonedDateTime decision = next.atZone(StockEventCollector.SEOUL);
		long days = ChronoUnit.DAYS.between(LocalDate.ofInstant(now, StockEventCollector.SEOUL), decision.toLocalDate());
		if (days != daysBefore) {
			return;
		}
		String title = "🏦 %s 새벽 %d시 미국 금리 결정 (%d/%d)".formatted(days == 1 ? "내일" : days + "일 뒤", decision.getHour(),
				decision.getMonthValue(), decision.getDayOfMonth());
		if (logRepository.existsByTitleAndStatusAndSentAtAfter(title, DeliveryStatus.SENT, now.minus(Duration.ofDays(2)))) {
			return;
		}
		List<EmbedField> figures = economyClient.fetch().stream().filter(item -> SHOWN.contains(item.name()) && item.value() != null)
				.map(item -> new EmbedField(item.name(), item.value().toPlainString() + item.unit(), true)).toList();
		discordSender.send(new DiscordEmbedMessage(EventType.STOCK_SCHEDULE, null, null, title,
				"발표 직후 미국 주식이 크게 움직일 수 있습니다.", DiscordNotificationSender.COLOR_WARNING_AMBER, figures), false);
	}
}
