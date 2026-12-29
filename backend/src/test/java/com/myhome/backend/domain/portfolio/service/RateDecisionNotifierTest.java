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
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class RateDecisionNotifierTest {

	@Test
	void remindsAWeekAndADayBeforeInKoreanTimeAndOnlyOnce() {
		FomcCalendar calendar = mock(FomcCalendar.class);
		DiscordNotificationSender discord = mock(DiscordNotificationSender.class);
		NotificationLogRepository logs = mock(NotificationLogRepository.class);
		Clock clock = mock(Clock.class);
		RateDecisionNotifier notifier = new RateDecisionNotifier(calendar, mock(UsEconomyClient.class), discord, logs, clock);
		when(discord.isConfigured()).thenReturn(true);
		when(calendar.next()).thenReturn(Instant.parse("2027-01-27T19:00:00Z"));

		// 07:30 in Seoul on 20, 21, 26 and 27 January.
		for (String morning : new String[] {"2027-01-19", "2027-01-20", "2027-01-25", "2027-01-26"}) {
			when(clock.instant()).thenReturn(Instant.parse(morning + "T22:30:00Z"));
			notifier.remind();
		}
		ArgumentCaptor<DiscordEmbedMessage> sent = ArgumentCaptor.forClass(DiscordEmbedMessage.class);
		verify(discord, times(2)).send(sent.capture(), eq(false));
		assertThat(sent.getAllValues()).extracting(DiscordEmbedMessage::title)
				.containsExactly("🏦 7일 뒤 새벽 4시 미국 금리 결정 (1/28)", "🏦 내일 새벽 4시 미국 금리 결정 (1/28)");

		when(logs.existsByTitleAndStatusAndSentAtAfter(anyString(), any(), any())).thenReturn(true);
		notifier.remind();
		verify(discord, times(2)).send(any(), eq(false));
	}
}
