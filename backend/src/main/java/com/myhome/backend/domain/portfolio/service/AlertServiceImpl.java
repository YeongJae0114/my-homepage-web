package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.EmbedField;
import com.myhome.backend.domain.portfolio.dto.AlertDtos.AlertRuleRequest;
import com.myhome.backend.domain.portfolio.dto.AlertDtos.AlertRuleResponse;
import com.myhome.backend.domain.portfolio.dto.AlertDtos.NotificationLogResponse;
import com.myhome.backend.domain.portfolio.dto.PortfolioNumbers;
import com.myhome.backend.domain.portfolio.entity.AlertRule;
import com.myhome.backend.domain.portfolio.entity.AlertRule.RuleType;
import com.myhome.backend.domain.portfolio.entity.AlertRuleTrigger;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.NotificationLog;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.Channel;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.DeliveryStatus;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.EventType;
import com.myhome.backend.domain.portfolio.repository.AlertRuleRepository;
import com.myhome.backend.domain.portfolio.repository.AlertRuleTriggerRepository;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.LedgerTransactionRepository;
import com.myhome.backend.domain.portfolio.repository.NotificationLogRepository;
import com.myhome.backend.domain.portfolio.service.HoldingsCalculator.Position;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@Service
@Transactional(readOnly = true)
public class AlertServiceImpl implements AlertService {

	private static final int DEFAULT_COOLDOWN_MINUTES = 240;
	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final DateTimeFormatter HOUR_MINUTE = DateTimeFormatter.ofPattern("HH:mm");
	/** Also the marker that finds held rows again; rows suppressed for other reasons are never resent. */
	static final String HELD_NOTE = "방해금지 시간: 아침 알림에 모아 보냅니다";
	private static final int OUTAGE_STREAK = 3;

	private final AlertRuleRepository ruleRepository;
	private final AlertRuleTriggerRepository triggerRepository;
	private final NotificationLogRepository logRepository;
	private final InstrumentRepository instrumentRepository;
	private final LedgerTransactionRepository transactionRepository;
	private final DiscordNotificationSender discordSender;
	private final Clock clock;
	/** ponytail: in memory, so a restart during an outage announces it again; store it if that gets noisy. */
	private final Map<String, Integer> collectionFailures = new ConcurrentHashMap<>();
	private final Set<String> announcedOutages = ConcurrentHashMap.newKeySet();

	@Autowired
	public AlertServiceImpl(
			AlertRuleRepository ruleRepository,
			AlertRuleTriggerRepository triggerRepository,
			NotificationLogRepository logRepository,
			InstrumentRepository instrumentRepository,
			LedgerTransactionRepository transactionRepository,
			DiscordNotificationSender discordSender
	) {
		this(ruleRepository, triggerRepository, logRepository, instrumentRepository, transactionRepository, discordSender, Clock.systemUTC());
	}

	AlertServiceImpl(
			AlertRuleRepository ruleRepository,
			AlertRuleTriggerRepository triggerRepository,
			NotificationLogRepository logRepository,
			InstrumentRepository instrumentRepository,
			LedgerTransactionRepository transactionRepository,
			DiscordNotificationSender discordSender,
			Clock clock
	) {
		this.ruleRepository = ruleRepository;
		this.triggerRepository = triggerRepository;
		this.logRepository = logRepository;
		this.instrumentRepository = instrumentRepository;
		this.transactionRepository = transactionRepository;
		this.discordSender = discordSender;
		this.clock = clock;
	}

	@Override
	public List<AlertRuleResponse> getRules() {
		List<AlertRule> rules = ruleRepository.findAllByOrderByIdDesc();
		Map<Long, Instrument> instruments = instrumentRepository.findAll().stream()
				.collect(Collectors.toMap(Instrument::getId, Function.identity()));
		return rules.stream()
				.map(rule -> AlertRuleResponse.from(rule, rule.getInstrumentId() == null ? null : instruments.get(rule.getInstrumentId())))
				.toList();
	}

	@Override
	@Transactional
	public AlertRuleResponse createRule(AlertRuleRequest request) {
		Instrument instrument = validateRequest(request);
		Instant now = clock.instant();
		AlertRule saved = ruleRepository.save(AlertRule.builder()
				.instrumentId(request.instrumentId())
				.ruleType(request.ruleType())
				.thresholdValue(request.thresholdValue())
				.oneShot(Boolean.TRUE.equals(request.oneShot()))
				.cooldownMinutes(request.cooldownMinutes() == null ? DEFAULT_COOLDOWN_MINUTES : request.cooldownMinutes())
				.enabled(request.enabled() == null || request.enabled())
				.memo(StringUtils.hasText(request.memo()) ? request.memo().trim() : null)
				.createdAt(now)
				.updatedAt(now)
				.build());
		return AlertRuleResponse.from(saved, instrument);
	}

	@Override
	@Transactional
	public AlertRuleResponse updateRule(Long id, AlertRuleRequest request) {
		AlertRule existing = ruleRepository.findById(id)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "알림 규칙을 찾을 수 없습니다"));
		Instrument instrument = validateRequest(request);
		boolean conditionChanged = !Objects.equals(existing.getInstrumentId(), request.instrumentId())
				|| existing.getRuleType() != request.ruleType()
				|| existing.getThresholdValue().compareTo(request.thresholdValue()) != 0;
		existing.update(
				request.instrumentId(),
				request.ruleType(),
				request.thresholdValue(),
				Boolean.TRUE.equals(request.oneShot()),
				request.cooldownMinutes() == null ? DEFAULT_COOLDOWN_MINUTES : request.cooldownMinutes(),
				request.enabled() == null || request.enabled(),
				StringUtils.hasText(request.memo()) ? request.memo().trim() : null,
				clock.instant());
		if (conditionChanged) {
			triggerRepository.deleteByRuleId(existing.getId());
		}
		return AlertRuleResponse.from(existing, instrument);
	}

	@Override
	@Transactional
	public void deleteRule(Long id) {
		if (!ruleRepository.existsById(id)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "알림 규칙을 찾을 수 없습니다");
		}
		ruleRepository.deleteById(id);
	}

	@Override
	public List<NotificationLogResponse> getLogs() {
		return logRepository.findTop30ByOrderBySentAtDesc().stream()
				.map(NotificationLogResponse::from)
				.toList();
	}

	@Override
	@Transactional
	public NotificationLogResponse sendTestNotification() {
		if (!discordSender.isConfigured()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "DISCORD_WEBHOOK_URL이 설정되지 않았습니다");
		}
		NotificationLog sent = discordSender.send(new DiscordEmbedMessage(
				EventType.TEST,
				null,
				null,
				"🔔 포트폴리오 Discord 알림 연결 확인",
				"홈서버 백엔드에서 보낸 테스트 메시지입니다. 장중 목표가·급등락 알림과 AI 브리핑이 이 채널로 전송됩니다.",
				DiscordNotificationSender.COLOR_REPORT_EMERALD,
				List.of(new EmbedField("상태", "연결 정상", true))), true);
		if (sent.getStatus() == DeliveryStatus.FAILED) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Discord 발송 실패: " + sent.getErrorMessage());
		}
		return NotificationLogResponse.from(sent);
	}

	@Override
	@Transactional
	public void evaluateQuotes(List<QuotedInstrument> quotes) {
		if (quotes == null || quotes.isEmpty() || !discordSender.isConfigured()) {
			return;
		}
		List<AlertRule> activeRules = ruleRepository.findByEnabledTrueOrderByIdAsc();
		if (activeRules.isEmpty()) {
			return;
		}

		Instant now = clock.instant();
		boolean quiet = discordSender.isQuietNow();
		Map<Long, BigDecimal> avgPriceByInstrument = computeWeightedAvgLocalPrice();
		Map<Long, QuotedInstrument> quoteByInstrument = quotes.stream()
				.collect(Collectors.toMap(q -> q.instrument().getId(), Function.identity(), (a, b) -> b));

		List<Long> globalRuleIds = activeRules.stream()
				.filter(rule -> rule.getInstrumentId() == null)
				.map(AlertRule::getId)
				.toList();
		Map<RuleInstrumentKey, AlertRuleTrigger> triggersByKey = new HashMap<>();
		if (!globalRuleIds.isEmpty()) {
			for (AlertRuleTrigger trigger : triggerRepository.findByRuleIdIn(globalRuleIds)) {
				triggersByKey.put(new RuleInstrumentKey(trigger.getRuleId(), trigger.getInstrumentId()), trigger);
			}
		}

		List<TriggeredHit> hits = new ArrayList<>();
		for (AlertRule rule : activeRules) {
			boolean globalRule = rule.getInstrumentId() == null;
			// A rule with a short cooldown would repeat the same line all night in the morning message.
			int cooldown = quiet ? Math.max(rule.getCooldownMinutes(), DEFAULT_COOLDOWN_MINUTES) : rule.getCooldownMinutes();
			if (!globalRule && !cooldownElapsed(rule.getLastTriggeredAt(), cooldown, now)) {
				continue;
			}
			List<QuotedInstrument> candidates = globalRule
					? quotes
					: (quoteByInstrument.containsKey(rule.getInstrumentId())
							? List.of(quoteByInstrument.get(rule.getInstrumentId())) : List.of());

			for (QuotedInstrument quoted : candidates) {
				Long instrumentId = quoted.instrument().getId();
				if (globalRule) {
					AlertRuleTrigger previous = triggersByKey.get(new RuleInstrumentKey(rule.getId(), instrumentId));
					Instant lastFired = previous == null ? null : previous.getLastTriggeredAt();
					if (!cooldownElapsed(lastFired, cooldown, now)) {
						continue;
					}
				}
				BigDecimal avgLocal = avgPriceByInstrument.get(instrumentId);
				String matchDetail = matchRule(rule, quoted, avgLocal);
				if (matchDetail != null) {
					hits.add(new TriggeredHit(rule, quoted, matchDetail, avgLocal != null));
					if (!globalRule) {
						break;
					}
				}
			}
		}

		if (hits.isEmpty()) {
			return;
		}

		if (quiet) {
			logRepository.saveAll(hits.stream()
					.map(hit -> NotificationLog.builder()
							.channel(Channel.DISCORD)
							.eventType(EventType.ALERT_RULE)
							.alertRuleId(hit.rule().getId())
							.title(hit.label())
							.bodyPreview(hit.detail())
							.status(DeliveryStatus.SUPPRESSED)
							.errorMessage(HELD_NOTE)
							.sentAt(now)
							.build())
					.toList());
			markTriggered(hits, triggersByKey, now);
			return;
		}

		List<EmbedField> fields = hits.stream()
				.map(hit -> new EmbedField(hit.label(), hit.detail(), false))
				.toList();

		Long singleRuleId = hits.stream().map(h -> h.rule().getId()).distinct().count() == 1
				? hits.get(0).rule().getId() : null;
		boolean anyLossSide = hits.stream().anyMatch(hit -> !hit.isGainSide());
		int color = anyLossSide
				? DiscordNotificationSender.COLOR_LOSS_BLUE
				: DiscordNotificationSender.COLOR_GAIN_RED;
		String title = hits.size() == 1
				? "⚡ 포트폴리오 시세 알림: " + hits.get(0).quoted().instrument().getName()
				: "⚡ 포트폴리오 시세 알림 (%d건 동시 도달)".formatted(hits.size());

		boolean anyHeld = hits.stream().anyMatch(TriggeredHit::held);
		boolean anyWatchOnly = hits.stream().anyMatch(hit -> !hit.held());
		String description = anyHeld && anyWatchOnly
				? "설정한 조건에 도달한 보유·관심 종목이 있습니다."
				: (anyHeld ? "설정한 조건에 도달한 보유 종목이 있습니다." : "설정한 조건에 도달한 관심 종목이 있습니다.");

		NotificationLog logEntry = discordSender.send(new DiscordEmbedMessage(
				EventType.ALERT_RULE,
				singleRuleId,
				null,
				title,
				description,
				color,
				fields), false);

		if (logEntry.getStatus() == DeliveryStatus.SENT) {
			markTriggered(hits, triggersByKey, now);
		}
	}

	@Override
	@Transactional
	public void sendHeldAlerts() {
		if (!discordSender.isConfigured() || discordSender.isQuietNow()) {
			return;
		}
		List<NotificationLog> held = logRepository.findByStatusAndErrorMessageAndSentAtAfterOrderByIdAsc(
				DeliveryStatus.SUPPRESSED, HELD_NOTE, clock.instant().minus(Duration.ofDays(1)));
		if (held.isEmpty()) {
			return;
		}
		Map<String, String> detailsByStock = new LinkedHashMap<>();
		for (NotificationLog entry : held) {
			String line = "%s · %s".formatted(HOUR_MINUTE.format(entry.getSentAt().atZone(SEOUL)), entry.getBodyPreview());
			detailsByStock.merge(entry.getTitle(), line, (before, next) -> before + "\n" + next);
		}
		NotificationLog sent = discordSender.send(new DiscordEmbedMessage(
				EventType.ALERT_RULE,
				null,
				null,
				"🌙 밤사이 시세 알림 (%d종목)".formatted(detailsByStock.size()),
				"방해금지 시간에 설정한 조건에 도달한 종목입니다. 가격은 도달한 시각 기준입니다.",
				DiscordNotificationSender.COLOR_WARNING_AMBER,
				detailsByStock.entrySet().stream()
						.map(entry -> new EmbedField(entry.getKey(), entry.getValue(), false))
						.toList()), false);
		if (sent.getStatus() == DeliveryStatus.SENT) {
			held.forEach(NotificationLog::markDelivered);
		}
	}

	@Override
	public void trackCollection(String market, boolean failed, String reason) {
		int streak = 0;
		if (failed) {
			streak = collectionFailures.merge(market, 1, Integer::sum);
		} else {
			collectionFailures.remove(market);
		}
		boolean announced = announcedOutages.contains(market);
		if (announced == failed || (failed && streak < OUTAGE_STREAK)
				|| !discordSender.isConfigured() || discordSender.isQuietNow()) {
			return;
		}
		NotificationLog sent = discordSender.send(new DiscordEmbedMessage(
				EventType.SYSTEM_ERROR,
				null,
				null,
				failed ? "⚠️ %s 시세를 받지 못하고 있습니다".formatted(market) : "✅ %s 시세 수집이 복구됐습니다".formatted(market),
				failed ? "%d번 연속 실패했습니다. 복구될 때까지 자산은 마지막으로 받은 시세로 계산됩니다.".formatted(streak)
						: "다시 최신 시세로 자산을 계산합니다.",
				failed ? DiscordNotificationSender.COLOR_WARNING_AMBER : DiscordNotificationSender.COLOR_REPORT_EMERALD,
				failed && StringUtils.hasText(reason) ? List.of(new EmbedField("사유", reason, false)) : List.of()), false);
		if (sent.getStatus() == DeliveryStatus.SENT) {
			if (failed) {
				announcedOutages.add(market);
			} else {
				announcedOutages.remove(market);
			}
		}
	}

	private void markTriggered(List<TriggeredHit> hits, Map<RuleInstrumentKey, AlertRuleTrigger> triggersByKey, Instant now) {
		Map<Long, AlertRule> triggeredRules = new LinkedHashMap<>();
		List<AlertRuleTrigger> triggersToSave = new ArrayList<>();
		for (TriggeredHit hit : hits) {
			triggeredRules.putIfAbsent(hit.rule().getId(), hit.rule());
			if (hit.rule().getInstrumentId() == null) {
				RuleInstrumentKey key = new RuleInstrumentKey(hit.rule().getId(), hit.quoted().instrument().getId());
				AlertRuleTrigger existingTrigger = triggersByKey.get(key);
				if (existingTrigger != null) {
					existingTrigger.markTriggered(now);
				} else {
					AlertRuleTrigger created = new AlertRuleTrigger(hit.rule().getId(), hit.quoted().instrument().getId(), now);
					triggersByKey.put(key, created);
					triggersToSave.add(created);
				}
			}
		}
		for (AlertRule rule : triggeredRules.values()) {
			rule.markTriggered(now);
		}
		if (!triggersToSave.isEmpty()) {
			triggerRepository.saveAll(triggersToSave);
		}
	}

	private Instrument validateRequest(AlertRuleRequest request) {
		RuleType type = request.ruleType();
		if ((type == RuleType.PRICE_ABOVE || type == RuleType.PRICE_BELOW) && request.instrumentId() == null) {
			throw new LedgerValidationException("목표가 알림은 종목을 선택해야 합니다");
		}
		if ((type == RuleType.PRICE_ABOVE || type == RuleType.PRICE_BELOW) && request.thresholdValue().signum() <= 0) {
			throw new LedgerValidationException("목표 가격은 0보다 커야 합니다");
		}
		if (type == RuleType.DAILY_CHANGE_PCT && request.thresholdValue().signum() == 0) {
			throw new LedgerValidationException("등락률 기준은 0이 아닌 값이어야 합니다 (양수: ±변동폭, 음수: 하락 기준)");
		}
		if (request.instrumentId() == null) {
			return null;
		}
		return instrumentRepository.findById(request.instrumentId())
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "종목을 찾을 수 없습니다"));
	}

	private Map<Long, BigDecimal> computeWeightedAvgLocalPrice() {
		Map<Long, BigDecimal> totalQty = new HashMap<>();
		Map<Long, BigDecimal> totalCostLocal = new HashMap<>();
		for (Position pos : HoldingsCalculator.replay(transactionRepository.findAllByOrderByTradeDateAscIdAsc()).positions().values()) {
			if (pos.quantity().signum() <= 0) {
				continue;
			}
			totalQty.merge(pos.instrumentId(), pos.quantity(), BigDecimal::add);
			totalCostLocal.merge(pos.instrumentId(), pos.costLocal(), BigDecimal::add);
		}
		Map<Long, BigDecimal> avg = new HashMap<>();
		for (Map.Entry<Long, BigDecimal> entry : totalQty.entrySet()) {
			BigDecimal qty = entry.getValue();
			BigDecimal cost = totalCostLocal.getOrDefault(entry.getKey(), BigDecimal.ZERO);
			if (qty.signum() > 0) {
				avg.put(entry.getKey(), cost.divide(qty, HoldingsCalculator.SCALE, RoundingMode.HALF_UP));
			}
		}
		return avg;
	}

	private static boolean cooldownElapsed(Instant lastTriggeredAt, int cooldownMinutes, Instant now) {
		if (lastTriggeredAt == null || cooldownMinutes <= 0) {
			return true;
		}
		return Duration.between(lastTriggeredAt, now).toMinutes() >= cooldownMinutes;
	}

	static String matchRule(AlertRule rule, QuotedInstrument quoted, BigDecimal avgLocalPrice) {
		BigDecimal price = quoted.price();
		BigDecimal threshold = rule.getThresholdValue();
		String unit = "KRW".equals(quoted.instrument().getTradingCurrency()) ? "원" : " " + quoted.instrument().getTradingCurrency();

		return switch (rule.getRuleType()) {
			case PRICE_ABOVE -> price.compareTo(threshold) >= 0
					? "현재가 **%s%s** (목표 상한 %s%s 이상)%s".formatted(
							fmt(price), unit, fmt(threshold), unit, memoSuffix(rule))
					: null;
			case PRICE_BELOW -> price.compareTo(threshold) <= 0
					? "현재가 **%s%s** (목표 하한 %s%s 이하)%s".formatted(
							fmt(price), unit, fmt(threshold), unit, memoSuffix(rule))
					: null;
			case DAILY_CHANGE_PCT -> {
				BigDecimal change = quoted.dailyChangePct();
				if (change == null) {
					yield null;
				}
				boolean matched = threshold.signum() > 0
						? change.abs().compareTo(threshold) >= 0
						: change.compareTo(threshold) <= 0;
				yield matched
						? "당일 등락률 **%s%%** · 현재가 %s%s (기준 %s%%)%s".formatted(
								signedPct(change), fmt(price), unit,
								threshold.signum() > 0 ? "±" + fmt(threshold) : fmt(threshold), memoSuffix(rule))
						: null;
			}
			case RETURN_RATE_ABOVE, RETURN_RATE_BELOW -> {
				if (avgLocalPrice == null || avgLocalPrice.signum() <= 0) {
					yield null;
				}
				BigDecimal returnPct = price.subtract(avgLocalPrice)
						.multiply(BigDecimal.valueOf(100))
						.divide(avgLocalPrice, 2, RoundingMode.HALF_UP);
				boolean matched = rule.getRuleType() == RuleType.RETURN_RATE_ABOVE
						? returnPct.compareTo(threshold) >= 0
						: returnPct.compareTo(threshold) <= 0;
				yield matched
						? "평단 대비 **%s%%** · 현재가 %s%s / 평단 %s%s (기준 %s%%)%s".formatted(
								signedPct(returnPct), fmt(price), unit, fmt(avgLocalPrice.setScale(
								"KRW".equals(quoted.instrument().getTradingCurrency()) ? 0 : 2, RoundingMode.HALF_UP)), unit,
								signedPct(threshold), memoSuffix(rule))
						: null;
			}
		};
	}

	private static String fmt(BigDecimal number) {
		return PortfolioNumbers.plain(number).toPlainString();
	}

	private static String signedPct(BigDecimal pct) {
		BigDecimal scaled = pct.setScale(2, RoundingMode.HALF_UP);
		return (scaled.signum() > 0 ? "+" : "") + scaled.toPlainString();
	}

	private static String memoSuffix(AlertRule rule) {
		return StringUtils.hasText(rule.getMemo()) ? " · " + rule.getMemo() : "";
	}

	private record RuleInstrumentKey(Long ruleId, Long instrumentId) {
	}

	private record TriggeredHit(AlertRule rule, QuotedInstrument quoted, String detail, boolean held) {
		String label() {
			return "%s %s (%s)".formatted(held ? "[보유]" : "[관심]", quoted.instrument().getName(), quoted.instrument().getSymbol());
		}

		boolean isGainSide() {
			return switch (rule.getRuleType()) {
				case PRICE_ABOVE, RETURN_RATE_ABOVE -> true;
				case PRICE_BELOW, RETURN_RATE_BELOW -> false;
				case DAILY_CHANGE_PCT -> quoted.dailyChangePct() != null && quoted.dailyChangePct().signum() >= 0;
			};
		}
	}
}
