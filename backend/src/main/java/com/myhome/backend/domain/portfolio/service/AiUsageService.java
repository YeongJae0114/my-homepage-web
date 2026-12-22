package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.IntegrationStatus;
import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.AiState;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.EventType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Estimated AI spending per provider and calendar month (KST).
 * The estimate can run low (a call that times out here may still be billed), so prepaid credit
 * without auto-recharge stays the real ceiling.
 */
@Slf4j
@Service
public class AiUsageService {

	/** Calls made with the unbilled Google project: counted, but they cost nothing. */
	public static final String GEMINI_FREE = "GEMINI_FREE";

	/** Gemini calls for Alex, the bedside app: billed to the same key, but with a budget of their own. */
	public static final String ALEX = "ALEX";

	/** About 3,000 won. */
	private static final BigDecimal ALEX_BUDGET_USD = new BigDecimal("2.00");
	private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
	private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);
	private static final BigDecimal NEAR_LIMIT = new BigDecimal("0.8");

	private final JdbcClient jdbcClient;
	private final DiscordNotificationSender discordSender;
	private final BigDecimal geminiBudgetUsd;
	private final BigDecimal openAiBudgetUsd;

	@Autowired
	public AiUsageService(JdbcClient jdbcClient, DiscordNotificationSender discordSender, PortfolioProperties properties) {
		this(jdbcClient, discordSender, properties.effectiveGeminiMonthlyBudgetUsd(), properties.effectiveOpenaiMonthlyBudgetUsd());
	}

	AiUsageService(JdbcClient jdbcClient, DiscordNotificationSender discordSender,
			BigDecimal geminiBudgetUsd, BigDecimal openAiBudgetUsd) {
		this.jdbcClient = jdbcClient;
		this.discordSender = discordSender;
		this.geminiBudgetUsd = geminiBudgetUsd;
		this.openAiBudgetUsd = openAiBudgetUsd;
	}

	/** USD per million tokens. */
	record Rate(BigDecimal input, BigDecimal cached, BigDecimal output) {

		static Rate of(String input, String cached, String output) {
			return new Rate(new BigDecimal(input), new BigDecimal(cached), new BigDecimal(output));
		}
	}

	/**
	 * Standard prices checked 2026-12-22 (Gemini Flash uses the price that applies from 2027-01-01).
	 * Cached Gemini input is counted at full price. Unknown models use the dearest known rate so the budget errs on the safe side.
	 * https://developers.openai.com/api/docs/pricing , https://aistudio.google.com/docs/pricing
	 */
	static Rate rateOf(String model) {
		if (model.startsWith("gpt-6-luna")) {
			return Rate.of("0.10", "0.01", "0.50");
		}
		if (model.startsWith("gpt-6.2-sol")) {
			return Rate.of("2", "0.10", "10");
		}
		if (model.startsWith("gpt-")) {
			return Rate.of("8", "0.40", "40");
		}
		if (model.contains("flash-lite")) {
			return Rate.of("0.30", "0.30", "2.50");
		}
		if (model.contains("flash")) {
			return Rate.of("1.50", "1.50", "7.50");
		}
		return Rate.of("4", "4", "20");
	}

	static BigDecimal cost(String model, long inputTokens, long cachedTokens, long outputTokens) {
		Rate rate = rateOf(model);
		return rate.input().multiply(BigDecimal.valueOf(inputTokens - cachedTokens))
				.add(rate.cached().multiply(BigDecimal.valueOf(cachedTokens)))
				.add(rate.output().multiply(BigDecimal.valueOf(outputTokens)))
				.divide(MILLION, 6, RoundingMode.HALF_UP);
	}

	/** cachedTokens is part of inputTokens; outputTokens includes reasoning. A failed insert must not lose a paid answer. */
	public void record(String provider, String model, long inputTokens, long cachedTokens, long outputTokens) {
		try {
			AiState before = GEMINI_FREE.equals(provider) ? null : state(provider);
			jdbcClient.sql("""
							insert into portfolio_ai_usage
							    (called_at, provider, model, input_tokens, cached_tokens, output_tokens, cost_usd)
							values (?, ?, ?, ?, ?, ?, ?)""")
					.params(OffsetDateTime.now(ZONE), provider, model, inputTokens, cachedTokens, outputTokens,
							GEMINI_FREE.equals(provider) ? BigDecimal.ZERO : cost(model, inputTokens, cachedTokens, outputTokens))
					.update();
			if (before != null && state(provider) != before) {
				notifyBudget(provider, state(provider));
			}
		} catch (RuntimeException exception) {
			log.error("AI usage or its budget alert could not be saved; the monthly budget may undercount.", exception);
		}
	}

	private void notifyBudget(String provider, AiState state) {
		String name = displayName(provider);
		boolean stopped = state == AiState.STOPPED;
		discordSender.send(new DiscordEmbedMessage(EventType.SYSTEM_ERROR, null, null,
				stopped ? "⛔ %s 이번 달 예산을 모두 썼습니다".formatted(name) : "⚠️ %s 사용량이 곧 부족해집니다".formatted(name),
				"이번 달 추정 사용액: $%s / $%s\n%s".formatted(
						spentThisMonth(provider).setScale(2, RoundingMode.HALF_UP), budgetOf(provider).toPlainString(),
						stopped ? "다음 달 1일까지 유료 호출을 멈춥니다."
								: ALEX.equals(provider) ? "다 쓰면 다음 달 1일까지 질문에 답하지 못합니다." : "남은 기간에는 저렴한 모델로 답변합니다."),
				DiscordNotificationSender.COLOR_WARNING_AMBER, List.of()), true);
	}

	private BigDecimal spentThisMonth(String provider) {
		return jdbcClient.sql("select coalesce(sum(cost_usd), 0) from portfolio_ai_usage where called_at >= ? and provider = ?")
				.params(YearMonth.now(ZONE).atDay(1).atStartOfDay(ZONE).toOffsetDateTime(), provider)
				.query(BigDecimal.class)
				.single();
	}

	private BigDecimal budgetOf(String provider) {
		return switch (provider) {
			case ALEX -> ALEX_BUDGET_USD;
			case IntegrationStatus.OPENAI -> openAiBudgetUsd;
			default -> geminiBudgetUsd;
		};
	}

	private static String displayName(String provider) {
		return switch (provider) {
			case ALEX -> "Alex";
			case IntegrationStatus.OPENAI -> "GPT";
			default -> "Gemini";
		};
	}

	public AiState state(String provider) {
		BigDecimal spent = spentThisMonth(provider);
		if (spent.compareTo(budgetOf(provider)) >= 0) {
			return AiState.STOPPED;
		}
		return spent.compareTo(budgetOf(provider).multiply(NEAR_LIMIT)) >= 0 ? AiState.LOW : AiState.OK;
	}

	/** From 80% of the budget, callers switch to their cheap model. */
	public boolean isNearLimit(String provider) {
		return state(provider) != AiState.OK;
	}

	public boolean isExhausted(String provider) {
		return state(provider) == AiState.STOPPED;
	}

	public String exhaustedMessage(String provider) {
		return "이번 달 %s 예산 $%s를 모두 썼습니다. 다음 달 1일에 다시 사용할 수 있습니다"
				.formatted(displayName(provider), budgetOf(provider).toPlainString());
	}

	public void requireBudget(String provider) {
		if (isExhausted(provider)) {
			throw new IllegalStateException(exhaustedMessage(provider));
		}
	}
}
