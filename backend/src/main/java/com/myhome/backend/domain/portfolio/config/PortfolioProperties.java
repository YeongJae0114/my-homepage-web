package com.myhome.backend.domain.portfolio.config;

import java.math.BigDecimal;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/** External market-data, AI report, and notification sources. Blank keys mean "not connected yet": features skip safely. */
@ConfigurationProperties(prefix = "portfolio")
public record PortfolioProperties(
		Duration requestTimeout,
		Duration syncDeadline,
		Kis kis,
		Kexim kexim,
		Toss toss,
		Gemini gemini,
		OpenAi openai,
		BigDecimal geminiMonthlyBudgetUsd,
		BigDecimal openaiMonthlyBudgetUsd,
		Discord discord
) {

	public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(5);
	public static final Duration DEFAULT_SYNC_DEADLINE = Duration.ofSeconds(15);
	public static final Duration DEFAULT_GEMINI_TIMEOUT = Duration.ofSeconds(75);
	/** Prepaid credit spread over three months: about $5 for Gemini and $2 for GPT. */
	public static final BigDecimal DEFAULT_GEMINI_MONTHLY_BUDGET_USD = new BigDecimal("1.60");
	public static final BigDecimal DEFAULT_OPENAI_MONTHLY_BUDGET_USD = new BigDecimal("0.65");
	public static final String DEFAULT_GEMINI_MODEL = "gemini-flash-latest";

	public static PortfolioProperties of(Duration requestTimeout, Duration syncDeadline, Kis kis, Kexim kexim) {
		return new PortfolioProperties(requestTimeout, syncDeadline, kis, kexim, null, null, null, null, null, null);
	}

	public Duration effectiveRequestTimeout() {
		return requestTimeout == null ? DEFAULT_REQUEST_TIMEOUT : requestTimeout;
	}

	public Duration effectiveSyncDeadline() {
		return syncDeadline == null ? DEFAULT_SYNC_DEADLINE : syncDeadline;
	}

	public Toss effectiveToss() {
		return toss == null ? new Toss("https://openapi.tossinvest.com", "", "") : toss;
	}

	public Gemini effectiveGemini() {
		return gemini == null
				? new Gemini("https://generativelanguage.googleapis.com", "", "", DEFAULT_GEMINI_MODEL, "", DEFAULT_GEMINI_TIMEOUT)
				: gemini;
	}

	public OpenAi effectiveOpenAi() {
		return openai == null ? new OpenAi("", "", "", "", null) : openai;
	}

	public BigDecimal effectiveGeminiMonthlyBudgetUsd() {
		return geminiMonthlyBudgetUsd == null ? DEFAULT_GEMINI_MONTHLY_BUDGET_USD : geminiMonthlyBudgetUsd;
	}

	public BigDecimal effectiveOpenaiMonthlyBudgetUsd() {
		return openaiMonthlyBudgetUsd == null ? DEFAULT_OPENAI_MONTHLY_BUDGET_USD : openaiMonthlyBudgetUsd;
	}

	public Discord effectiveDiscord() {
		return discord == null ? new Discord("", "", true, "", "") : discord;
	}

	public record Kis(String baseUrl, String appKey, String appSecret) {

		public boolean configured() {
			return StringUtils.hasText(appKey) && StringUtils.hasText(appSecret);
		}
	}

	public record Kexim(String baseUrl, String apiKey) {

		public boolean configured() {
			return StringUtils.hasText(apiKey);
		}
	}

	public record Toss(String baseUrl, String clientId, String clientSecret) {

		public String effectiveBaseUrl() {
			return StringUtils.hasText(baseUrl) ? baseUrl : "https://openapi.tossinvest.com";
		}

		public boolean configured() {
			return StringUtils.hasText(clientId) && StringUtils.hasText(clientSecret);
		}
	}

	/** freeApiKey belongs to a Google project without billing. Google may use what it receives to improve its products. */
	public record Gemini(String baseUrl, String apiKey, String freeApiKey, String model, String proModel, Duration requestTimeout) {

		public static Gemini of(String baseUrl, String apiKey, String model, Duration requestTimeout) {
			return new Gemini(baseUrl, apiKey, "", model, "", requestTimeout);
		}

		public String effectiveBaseUrl() {
			return StringUtils.hasText(baseUrl) ? baseUrl.trim().replaceAll("/+$", "") : "https://generativelanguage.googleapis.com";
		}

		public String effectiveModel() {
			String cleaned = cleanModelName(model);
			return cleaned == null ? DEFAULT_GEMINI_MODEL : cleaned;
		}

		/** Optional higher-tier model for deep weekly letters & 1:1 advisor coaching; falls back to effectiveModel(). */
		public String effectiveProModel() {
			return cleanModelName(proModel);
		}

		private static String cleanModelName(String raw) {
			if (!StringUtils.hasText(raw)) {
				return null;
			}
			String cleaned = raw.trim().replace("\"", "").replace("'", "").trim();
			if (cleaned.startsWith("models/")) {
				cleaned = cleaned.substring("models/".length());
			}
			// Guard against accidental display names with spaces in secret values
			if (cleaned.isEmpty() || cleaned.contains(" ")) {
				return null;
			}
			return cleaned;
		}

		public Duration effectiveTimeout() {
			return requestTimeout == null ? DEFAULT_GEMINI_TIMEOUT : requestTimeout;
		}

		public boolean configured() {
			return StringUtils.hasText(apiKey);
		}
	}

	public record OpenAi(String baseUrl, String apiKey, String model, String lightModel, Duration requestTimeout) {

		public String effectiveBaseUrl() {
			return StringUtils.hasText(baseUrl) ? baseUrl : "https://api.openai.com";
		}

		public String effectiveModel() {
			return StringUtils.hasText(model) ? model.trim() : "gpt-6.2-sol";
		}

		/** Used when the monthly budget is nearly spent. */
		public String effectiveLightModel() {
			return StringUtils.hasText(lightModel) ? lightModel.trim() : "gpt-6-luna";
		}

		public Duration effectiveTimeout() {
			return requestTimeout == null ? Duration.ofSeconds(150) : requestTimeout;
		}

		public boolean configured() {
			return StringUtils.hasText(apiKey);
		}
	}

	/** The market and event channels are optional: without one, its messages go to webhookUrl like everything else. */
	public record Discord(String webhookUrl, String publicPortfolioUrl, Boolean quietHoursEnabled, String marketWebhookUrl,
			String eventWebhookUrl) {

		public String marketWebhook() {
			return StringUtils.hasText(marketWebhookUrl) ? marketWebhookUrl.trim() : webhookUrl.trim();
		}

		/** Schedules and filings of the owner's stocks. */
		public String eventWebhook() {
			return StringUtils.hasText(eventWebhookUrl) ? eventWebhookUrl.trim() : webhookUrl.trim();
		}

		public boolean configured() {
			return StringUtils.hasText(webhookUrl);
		}

		public boolean isQuietHoursEnabled() {
			return quietHoursEnabled == null || quietHoursEnabled;
		}
	}
}
