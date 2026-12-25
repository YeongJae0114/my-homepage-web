package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.dto.AlertDtos.AlertRuleRequest;
import com.myhome.backend.domain.portfolio.entity.AlertRule;
import com.myhome.backend.domain.portfolio.entity.AlertRule.RuleType;
import com.myhome.backend.domain.portfolio.entity.AlertRuleTrigger;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.AssetClass;
import com.myhome.backend.domain.portfolio.entity.Instrument.InstrumentType;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.Instrument.Region;
import com.myhome.backend.domain.portfolio.entity.Instrument.TaxType;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction.TransactionType;
import com.myhome.backend.domain.portfolio.entity.NotificationLog;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.Channel;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.DeliveryStatus;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.EventType;
import com.myhome.backend.domain.portfolio.repository.AlertRuleRepository;
import com.myhome.backend.domain.portfolio.repository.AlertRuleTriggerRepository;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.LedgerTransactionRepository;
import com.myhome.backend.domain.portfolio.repository.NotificationLogRepository;
import com.myhome.backend.domain.portfolio.service.AlertService.QuotedInstrument;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

class AlertServiceImplTest {

	@Test
	void globalDropRuleCapturesAllMatchingStocksAndTracksCooldownIndependentlyPerInstrument() {
		Instant t0 = Instant.parse("2026-12-18T02:00:00Z");
		AtomicReference<Instant> currentInstant = new AtomicReference<>(t0);
		Clock mutableClock = new Clock() {
			@Override
			public java.time.ZoneId getZone() {
				return ZoneOffset.UTC;
			}

			@Override
			public Clock withZone(java.time.ZoneId zone) {
				return this;
			}

			@Override
			public Instant instant() {
				return currentInstant.get();
			}
		};

		AlertRuleRepository ruleRepo = mock(AlertRuleRepository.class);
		AlertRuleTriggerRepository triggerRepo = mock(AlertRuleTriggerRepository.class);
		NotificationLogRepository logRepo = mock(NotificationLogRepository.class);
		InstrumentRepository instrumentRepo = mock(InstrumentRepository.class);
		LedgerTransactionRepository txRepo = mock(LedgerTransactionRepository.class);
		DiscordNotificationSender discordSender = mock(DiscordNotificationSender.class);

		AlertRule globalDropRule = AlertRule.builder()
				.instrumentId(null)
				.ruleType(RuleType.DAILY_CHANGE_PCT)
				.thresholdValue(new BigDecimal("-3.0"))
				.oneShot(false)
				.cooldownMinutes(240)
				.enabled(true)
				.memo("급락 악재 경보")
				.createdAt(t0.minusSeconds(3600))
				.updatedAt(t0.minusSeconds(3600))
				.build();
		ReflectionTestUtils.setField(globalDropRule, "id", 100L);

		Instrument heldHyundai = instrument(1L, "005380", "현대차", Market.KRX, false);
		Instrument watchedNvda = instrument(2L, "NVDA", "엔비디아", Market.NASDAQ, true);
		Instrument watchedTsla = instrument(3L, "TSLA", "테슬라", Market.NASDAQ, true);

		// Hyundai is held (qty 5); NVDA and TSLA are watchlist-only
		LedgerTransaction buyHyundai = LedgerTransaction.builder()
				.id(1L)
				.accountId(1L)
				.type(TransactionType.BUY)
				.tradeDate(LocalDate.of(2026, 12, 1))
				.instrumentId(1L)
				.quantity(new BigDecimal("5"))
				.price(new BigDecimal("250000"))
				.amount(new BigDecimal("1250000"))
				.fxRate(BigDecimal.ONE)
				.fee(BigDecimal.ZERO)
				.tax(BigDecimal.ZERO)
				.build();

		List<AlertRuleTrigger> storedTriggers = new ArrayList<>();
		when(discordSender.isConfigured()).thenReturn(true);
		when(ruleRepo.findByEnabledTrueOrderByIdAsc()).thenReturn(List.of(globalDropRule));
		when(txRepo.findAllByOrderByTradeDateAscIdAsc()).thenReturn(List.of(buyHyundai));
		when(triggerRepo.findByRuleIdIn(anyCollection())).thenAnswer(inv -> List.copyOf(storedTriggers));
		when(triggerRepo.saveAll(any())).thenAnswer(inv -> {
			Iterable<AlertRuleTrigger> saved = inv.getArgument(0);
			saved.forEach(storedTriggers::add);
			return saved;
		});
		when(discordSender.send(any(DiscordEmbedMessage.class), anyBoolean())).thenAnswer(inv -> NotificationLog.builder()
				.channel(Channel.DISCORD)
				.eventType(EventType.ALERT_RULE)
				.title("sent")
				.status(DeliveryStatus.SENT)
				.sentAt(currentInstant.get())
				.build());

		AlertServiceImpl service = new AlertServiceImpl(
				ruleRepo, triggerRepo, logRepo, instrumentRepo, txRepo, discordSender, mutableClock);

		// Pass 1 (t0): Hyundai (-3.5%) AND NVDA (-4.8%) drop simultaneously; TSLA is -1.0% (not triggered)
		service.evaluateQuotes(List.of(
				new QuotedInstrument(heldHyundai, new BigDecimal("240000"), new BigDecimal("-3.50")),
				new QuotedInstrument(watchedNvda, new BigDecimal("130.00"), new BigDecimal("-4.80")),
				new QuotedInstrument(watchedTsla, new BigDecimal("350.00"), new BigDecimal("-1.00"))));

		ArgumentCaptor<DiscordEmbedMessage> embedCaptor = ArgumentCaptor.forClass(DiscordEmbedMessage.class);
		verify(discordSender, times(1)).send(embedCaptor.capture(), anyBoolean());
		DiscordEmbedMessage firstMsg = embedCaptor.getValue();
		assertThat(firstMsg.title()).contains("2건 동시 도달");
		assertThat(firstMsg.description()).contains("보유·관심 종목");
		assertThat(firstMsg.color()).isEqualTo(DiscordNotificationSender.COLOR_LOSS_BLUE);
		assertThat(firstMsg.fields()).hasSize(2);
		assertThat(firstMsg.fields().get(0).name()).isEqualTo("[보유] 현대차 (005380)");
		assertThat(firstMsg.fields().get(1).name()).isEqualTo("[관심] 엔비디아 (NVDA)");
		assertThat(storedTriggers).hasSize(2);

		// Pass 2 (t0 + 30 min): Hyundai (-4.0%) & NVDA (-5.5%) stay suppressed by 240m cooldown,
		// while TSLA newly plunges (-4.2%) and MUST alert immediately!
		currentInstant.set(t0.plusSeconds(30 * 60));
		service.evaluateQuotes(List.of(
				new QuotedInstrument(heldHyundai, new BigDecimal("238000"), new BigDecimal("-4.00")),
				new QuotedInstrument(watchedNvda, new BigDecimal("128.00"), new BigDecimal("-5.50")),
				new QuotedInstrument(watchedTsla, new BigDecimal("335.00"), new BigDecimal("-4.20"))));

		verify(discordSender, times(2)).send(embedCaptor.capture(), anyBoolean());
		DiscordEmbedMessage secondMsg = embedCaptor.getValue();
		assertThat(secondMsg.title()).contains("테슬라");
		assertThat(secondMsg.description()).contains("관심 종목");
		assertThat(secondMsg.fields()).hasSize(1);
		assertThat(secondMsg.fields().get(0).name()).isEqualTo("[관심] 테슬라 (TSLA)");
		assertThat(storedTriggers).hasSize(3);

		// Pass 3 (t0 + 250 min): Cooldown (240m) elapsed for Hyundai, still active for TSLA (only 220m elapsed)
		currentInstant.set(t0.plusSeconds(250 * 60));
		service.evaluateQuotes(List.of(
				new QuotedInstrument(heldHyundai, new BigDecimal("235000"), new BigDecimal("-5.10")),
				new QuotedInstrument(watchedTsla, new BigDecimal("330.00"), new BigDecimal("-5.00"))));

		verify(discordSender, times(3)).send(embedCaptor.capture(), anyBoolean());
		DiscordEmbedMessage thirdMsg = embedCaptor.getValue();
		assertThat(thirdMsg.fields()).hasSize(1);
		assertThat(thirdMsg.fields().get(0).name()).isEqualTo("[보유] 현대차 (005380)");
	}

	@Test
	void updatingRuleThresholdClearsPreviousPerInstrumentTriggerCooldowns() {
		Instant now = Instant.parse("2026-12-18T02:00:00Z");
		AlertRuleRepository ruleRepo = mock(AlertRuleRepository.class);
		AlertRuleTriggerRepository triggerRepo = mock(AlertRuleTriggerRepository.class);
		AlertRule existing = AlertRule.builder()
				.instrumentId(null)
				.ruleType(RuleType.DAILY_CHANGE_PCT)
				.thresholdValue(new BigDecimal("-3.0"))
				.oneShot(false)
				.cooldownMinutes(240)
				.enabled(true)
				.createdAt(now)
				.updatedAt(now)
				.build();
		ReflectionTestUtils.setField(existing, "id", 55L);
		when(ruleRepo.findById(55L)).thenReturn(Optional.of(existing));

		AlertServiceImpl service = new AlertServiceImpl(
				ruleRepo, triggerRepo, mock(NotificationLogRepository.class),
				mock(InstrumentRepository.class), mock(LedgerTransactionRepository.class),
				mock(DiscordNotificationSender.class), Clock.fixed(now, ZoneOffset.UTC));

		// Changing memo only should NOT clear trigger cooldowns
		service.updateRule(55L, new AlertRuleRequest(null, RuleType.DAILY_CHANGE_PCT, new BigDecimal("-3.0"), false, 240, true, "메모 변경"));
		verify(triggerRepo, never()).deleteByRuleId(55L);

		// Changing threshold (-3.0 -> -5.0) MUST clear stale trigger cooldowns
		service.updateRule(55L, new AlertRuleRequest(null, RuleType.DAILY_CHANGE_PCT, new BigDecimal("-5.0"), false, 240, true, "기준 변경"));
		verify(triggerRepo, times(1)).deleteByRuleId(55L);
	}

	@Test
	void overnightHitsAreHeldOnceAndSentTogetherInTheMorning() {
		Instant night = Instant.parse("2026-12-17T14:45:00Z"); // 23:45 KST
		AlertRuleRepository ruleRepo = mock(AlertRuleRepository.class);
		NotificationLogRepository logRepo = mock(NotificationLogRepository.class);
		LedgerTransactionRepository txRepo = mock(LedgerTransactionRepository.class);
		DiscordNotificationSender discord = mock(DiscordNotificationSender.class);
		Instrument nvda = instrument(2L, "NVDA", "엔비디아", Market.NASDAQ, true);
		AlertRule target = AlertRule.builder().instrumentId(2L).ruleType(RuleType.PRICE_BELOW)
				.thresholdValue(new BigDecimal("130")).cooldownMinutes(0).enabled(true)
				.createdAt(night).updatedAt(night).build();
		ReflectionTestUtils.setField(target, "id", 7L);
		List<NotificationLog> held = new ArrayList<>();
		when(discord.isConfigured()).thenReturn(true);
		when(discord.isQuietNow()).thenReturn(true);
		when(ruleRepo.findByEnabledTrueOrderByIdAsc()).thenReturn(List.of(target));
		when(logRepo.saveAll(any())).thenAnswer(inv -> {
			Iterable<NotificationLog> rows = inv.getArgument(0);
			rows.forEach(held::add);
			return held;
		});
		AlertServiceImpl service = new AlertServiceImpl(ruleRepo, mock(AlertRuleTriggerRepository.class), logRepo,
				mock(InstrumentRepository.class), txRepo, discord, Clock.fixed(night, ZoneOffset.UTC));

		List<QuotedInstrument> dip = List.of(new QuotedInstrument(nvda, new BigDecimal("129.50"), null));
		service.evaluateQuotes(dip);
		service.evaluateQuotes(dip); // five minutes later, still below: no second row
		service.sendHeldAlerts(); // still night
		verify(discord, never()).send(any(), anyBoolean());
		assertThat(held).hasSize(1);
		assertThat(held.get(0).getStatus()).isEqualTo(DeliveryStatus.SUPPRESSED);

		when(discord.isQuietNow()).thenReturn(false);
		when(logRepo.findByStatusAndErrorMessageAndSentAtAfterOrderByIdAsc(any(), any(), any())).thenReturn(held);
		when(discord.send(any(), anyBoolean())).thenReturn(log(DeliveryStatus.FAILED), log(DeliveryStatus.SENT));
		service.sendHeldAlerts();
		assertThat(held.get(0).getStatus()).as("kept for the next try").isEqualTo(DeliveryStatus.SUPPRESSED);
		service.sendHeldAlerts();
		assertThat(held.get(0).getStatus()).isEqualTo(DeliveryStatus.SENT);

		ArgumentCaptor<DiscordEmbedMessage> message = ArgumentCaptor.forClass(DiscordEmbedMessage.class);
		verify(discord, times(2)).send(message.capture(), anyBoolean());
		assertThat(message.getValue().title()).contains("1종목");
		assertThat(message.getValue().fields()).singleElement().satisfies(field -> {
			assertThat(field.name()).isEqualTo("[관심] 엔비디아 (NVDA)");
			assertThat(field.value()).startsWith("23:45 · ").contains("129.5");
		});
	}

	@Test
	void collectionOutageAndRecoveryAreAnnouncedOnceEachOutsideQuietHours() {
		DiscordNotificationSender discord = mock(DiscordNotificationSender.class);
		when(discord.isConfigured()).thenReturn(true);
		when(discord.send(any(), anyBoolean())).thenReturn(log(DeliveryStatus.SENT));
		AlertServiceImpl service = new AlertServiceImpl(mock(AlertRuleRepository.class), mock(AlertRuleTriggerRepository.class),
				mock(NotificationLogRepository.class), mock(InstrumentRepository.class), mock(LedgerTransactionRepository.class),
				discord, Clock.systemUTC());

		service.trackCollection("미국", true, "timeout");
		service.trackCollection("미국", true, "timeout");
		service.trackCollection("미국", false, null); // a short blip stays silent
		when(discord.isQuietNow()).thenReturn(true);
		for (int i = 0; i < 5; i++) {
			service.trackCollection("미국", true, "timeout");
		}
		verify(discord, never()).send(any(), anyBoolean());

		when(discord.isQuietNow()).thenReturn(false);
		service.trackCollection("미국", true, "timeout");
		service.trackCollection("미국", true, "timeout");
		service.trackCollection("국내", false, null); // another market does not end this outage
		verify(discord, times(1)).send(any(), anyBoolean());
		service.trackCollection("미국", false, null);
		service.trackCollection("미국", false, null);
		verify(discord, times(2)).send(any(), anyBoolean());
	}

	@Test
	void foreignAveragePriceKeepsItsCents() {
		AlertRule rule = AlertRule.builder().ruleType(RuleType.RETURN_RATE_BELOW).thresholdValue(new BigDecimal("-5")).build();
		Instrument usStock = instrument(2L, "TEST", "테스트", Market.NASDAQ, false);
		assertThat(AlertServiceImpl.matchRule(rule, new QuotedInstrument(usStock, new BigDecimal("11"), null), new BigDecimal("12.3412")))
				.contains("평단 12.34 USD");
	}

	private static NotificationLog log(DeliveryStatus status) {
		return NotificationLog.builder().channel(Channel.DISCORD).eventType(EventType.ALERT_RULE)
				.title("log").status(status).sentAt(Instant.EPOCH).build();
	}

	private static Instrument instrument(Long id, String symbol, String name, Market market, boolean watched) {
		Instrument inst = Instrument.builder()
				.symbol(symbol)
				.name(name)
				.market(market)
				.tradingCurrency(market == Market.KRX ? "KRW" : "USD")
				.instrumentType(InstrumentType.STOCK)
				.underlyingAssetClass(AssetClass.EQUITY)
				.exposureRegion(market == Market.KRX ? Region.KR : Region.US)
				.fxHedged(false)
				.taxType(market == Market.KRX ? TaxType.DOMESTIC_STOCK : TaxType.FOREIGN_STOCK)
				.active(true)
				.watched(watched)
				.build();
		ReflectionTestUtils.setField(inst, "id", id);
		return inst;
	}
}
