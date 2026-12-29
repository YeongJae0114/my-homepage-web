package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.client.FomcCalendar;
import com.myhome.backend.domain.portfolio.client.UsEconomyClient;
import com.myhome.backend.domain.portfolio.repository.NotificationLogRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class RateDecisionNotifierTest {

	@Test
	void remindsAWeekBeforeInTheMorningAndTheEveningBefore() {
		FomcCalendar calendar = mock(FomcCalendar.class);
		DiscordNotificationSender discord = mock(DiscordNotificationSender.class);
		NotificationLogRepository logs = mock(NotificationLogRepository.class);
		Clock clock = mock(Clock.class);
		RateDecisionNotifier notifier = new RateDecisionNotifier(calendar, mock(UsEconomyClient.class), discord, logs, clock);
		when(discord.isConfigured()).thenReturn(true);
		when(calendar.next()).thenReturn(Instant.parse("2027-01-27T19:00:00Z"));

		// Every day from 19 to 28 January in Seoul: 07:30 asks for a week ahead, 21:00 for tomorrow.
		for (Instant day = Instant.parse("2027-01-18T22:30:00Z"); day.isBefore(Instant.parse("2027-01-28T00:00:00Z")); day = day.plus(Duration.ofDays(1))) {
			when(clock.instant()).thenReturn(day);
			notifier.remind(7);
			when(clock.instant()).thenReturn(day.plus(Duration.ofMinutes(13 * 60 + 30)));
			notifier.remind(1);
		}
		ArgumentCaptor<DiscordEmbedMessage> sent = ArgumentCaptor.forClass(DiscordEmbedMessage.class);
		verify(discord, times(2)).send(sent.capture(), eq(false));
		assertThat(sent.getAllValues()).extracting(DiscordEmbedMessage::title)
				.containsExactly("🏦 7일 뒤 새벽 4시 미국 금리 결정 (1/28)", "🏦 내일 새벽 4시 미국 금리 결정 (1/28)");

		when(clock.instant()).thenReturn(Instant.parse("2027-01-27T12:00:00Z"));
		when(logs.existsByTitleAndStatusAndSentAtAfter(anyString(), any(), any())).thenReturn(true);
		notifier.remind(1);
		verify(discord, times(2)).send(any(), eq(false));
	}
}
