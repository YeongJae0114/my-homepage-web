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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
	private static final int MAX_DISCORD_EMBED_FIELDS = 25;

	private final AlertRuleRepository ruleRepository;
	private final AlertRuleTriggerRepository triggerRepository;
	private final NotificationLogRepository logRepository;
	private final InstrumentRepository instrumentRepository;
	private final LedgerTransactionRepository transactionRepository;
	private final DiscordNotificationSender discordSender;
	private final Clock clock;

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
			if (!globalRule && !cooldownElapsed(rule.getLastTriggeredAt(), rule.getCooldownMinutes(), now)) {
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
					if (!cooldownElapsed(lastFired, rule.getCooldownMinutes(), now)) {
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

		List<EmbedField> fields = new ArrayList<>();
		int displayLimit = hits.size() > MAX_DISCORD_EMBED_FIELDS ? MAX_DISCORD_EMBED_FIELDS - 1 : hits.size();
		for (int i = 0; i < displayLimit; i++) {
			TriggeredHit hit = hits.get(i);
			String scopeBadge = hit.held() ? "[보유]" : "[관심]";
			fields.add(new EmbedField(
					"%s %s (%s)".formatted(scopeBadge, hit.quoted().instrument().getName(), hit.quoted().instrument().getSymbol()),
					hit.detail(),
					false));
		}
		if (hits.size() > displayLimit) {
			fields.add(new EmbedField(
					"추가 도달 종목",
					"외 %d개 종목이 조건에 동시 도달했습니다. 포트폴리오 화면에서 확인해 주세요.".formatted(hits.size() - displayLimit),
					false));
		}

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
								signedPct(returnPct), fmt(price), unit, fmt(avgLocalPrice.setScale(0, RoundingMode.HALF_UP)), unit,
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
		boolean isGainSide() {
			return switch (rule.getRuleType()) {
				case PRICE_ABOVE, RETURN_RATE_ABOVE -> true;
				case PRICE_BELOW, RETURN_RATE_BELOW -> false;
				case DAILY_CHANGE_PCT -> quoted.dailyChangePct() != null && quoted.dailyChangePct().signum() >= 0;
			};
		}
	}
}
