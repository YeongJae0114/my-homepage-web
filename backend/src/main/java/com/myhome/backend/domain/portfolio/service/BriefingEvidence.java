package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.GeminiReportClient.DirectionItem;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient.NewsHeadline;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.BriefingDirection;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.BriefingSource;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.StockReason;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.util.StringUtils;

final class BriefingEvidence {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final Map<String, List<String>> NEWS_ALIASES = Map.ofEntries(
			Map.entry("NVDA", List.of("Nvidia", "엔비디아")), Map.entry("AAPL", List.of("Apple", "애플")),
			Map.entry("MSFT", List.of("Microsoft", "마이크로소프트")), Map.entry("TSLA", List.of("Tesla", "테슬라")),
			Map.entry("AMZN", List.of("Amazon", "아마존")), Map.entry("META", List.of("Meta Platforms", "메타")),
			Map.entry("GOOGL", List.of("Alphabet", "Google", "알파벳", "구글")),
			Map.entry("PLTR", List.of("Palantir", "팔란티어")), Map.entry("005930", List.of("삼성전자", "Samsung Electronics")),
			Map.entry("000660", List.of("SK hynix", "SK하이닉스")), Map.entry("005380", List.of("현대차", "현대자동차", "Hyundai Motor")),
			Map.entry("035420", List.of("NAVER", "네이버")), Map.entry("035720", List.of("Kakao", "카카오")));

	record Quote(String symbol, String name, BigDecimal changePct, String source,
			String comparisonName, BigDecimal comparisonPct, boolean ownerTracked) {
		Quote(String symbol, String name, BigDecimal changePct, String source, String comparisonName, BigDecimal comparisonPct) {
			this(symbol, name, changePct, source, comparisonName, comparisonPct, false);
		}
	}

	record News(BriefingSource source, String summary) {
	}

	private final LocalDate tradingDate;
	private final Map<String, Quote> quotes;
	private final Map<String, News> news = new LinkedHashMap<>();
	private final Map<String, List<String>> newsByQuote = new LinkedHashMap<>();

	BriefingEvidence(LocalDate tradingDate, Instant cutoff, Map<String, Quote> quotes, List<NewsHeadline> headlines) {
		this.tradingDate = tradingDate;
		this.quotes = quotes;
		for (NewsHeadline headline : headlines) {
			if (headline.publishedAt() == null || headline.publishedAt().isAfter(cutoff)) {
				continue;
			}
			String id = "N" + (news.size() + 1);
			news.put(id, new News(new BriefingSource(headline.source(), headline.title(),
					articleUrl(headline.url()), headline.publishedAt().atZone(SEOUL).toOffsetDateTime()), headline.summary()));
		}
		quotes.forEach((id, quote) -> newsByQuote.put(id, news.entrySet().stream()
				.filter(entry -> mentions(quote, entry.getValue()))
				.map(Map.Entry::getKey).toList()));
	}

	LocalDate tradingDate() {
		return tradingDate;
	}

	Map<String, Object> promptData() {
		return Map.of("tradingDate", tradingDate, "quotes", quotes, "news", news, "newsIdsByQuote", newsByQuote);
	}

	List<StockReason> reasons(BriefingDirection direction, List<DirectionItem> items) {
		List<StockReason> reasons = new ArrayList<>();
		Map<String, Quote> remaining = new LinkedHashMap<>(quotes);
		for (DirectionItem item : items) {
			if (item == null || item.quoteId() == null) {
				continue;
			}
			Quote quote = remaining.get(item.quoteId());
			if (quote == null || !matchesDirection(direction, quote)) {
				continue;
			}
			remaining.remove(item.quoteId());
			News cited = item.newsId() != null && newsByQuote.get(item.quoteId()).contains(item.newsId())
					&& StringUtils.hasText(item.event()) && StringUtils.hasText(item.explanation()) ? news.get(item.newsId()) : null;
			reasons.add(new StockReason(quote.symbol(), quote.name(), quote.changePct(), quote.source(),
					quote.comparisonName(), quote.comparisonPct(), cited == null ? null : clip(item.event(), 160),
					cited == null ? comparisonExplanation(quote) : clip(item.explanation(), 240),
					cited == null ? null : clip(item.watchPoint(), 120), cited == null ? List.of() : List.of(cited.source())));
			if (reasons.size() == 3) {
				break;
			}
		}
		// Preserve observed moves when the model cannot cite a reason or omits the movers entirely.
		remaining.values().stream().filter(quote -> matchesDirection(direction, quote))
				.sorted(Comparator.comparing(Quote::ownerTracked)
						.thenComparing(quote -> quote.changePct().abs()).reversed())
				.limit(3 - reasons.size())
				.forEach(quote -> reasons.add(new StockReason(quote.symbol(), quote.name(), quote.changePct(), quote.source(),
						quote.comparisonName(), quote.comparisonPct(), null, comparisonExplanation(quote), null, List.of())));
		return List.copyOf(reasons);
	}

	private static boolean matchesDirection(BriefingDirection direction, Quote quote) {
		return direction == BriefingDirection.BULLISH ? quote.changePct().signum() > 0 : quote.changePct().signum() < 0;
	}

	private static String comparisonExplanation(Quote quote) {
		if (quote.comparisonPct() != null && quote.comparisonPct().signum() == quote.changePct().signum()) {
			return quote.comparisonName() + "와 같은 방향으로 움직였습니다. 개별 원인은 확인되지 않았습니다.";
		}
		return "확인한 자료에서 개별 등락 원인을 찾지 못했습니다.";
	}

	private static boolean mentions(Quote quote, News news) {
		String text = news.source().title() + " " + (news.summary() == null ? "" : news.summary());
		if (matchesName(text, quote.name()) || NEWS_ALIASES.getOrDefault(quote.symbol(), List.of()).stream()
				.anyMatch(alias -> matchesName(text, alias))) {
			return true;
		}
		// Short US ticker symbols can be ordinary words. Only accept explicit ticker notation for them.
		String symbol = Pattern.quote(quote.symbol());
		String match = quote.symbol().length() <= 3
				? "(?:\\$" + symbol + "\\b|\\(" + symbol + "\\)|:" + symbol + "\\b)"
				: "(?<![A-Za-z0-9])" + symbol + "(?![A-Za-z0-9])";
		return Pattern.compile(match).matcher(text).find();
	}

	private static boolean matchesName(String text, String name) {
		String normalized = name.toLowerCase(Locale.ROOT).trim().replaceAll("\\s*\\([^)]*\\)\\s*$", "");
		return normalized.length() >= 2 && !normalized.matches("[A-Za-z0-9]{1,3}")
				&& Pattern.compile("(?<![a-z0-9])" + Pattern.quote(normalized) + "(?![a-z0-9])")
						.matcher(text.toLowerCase(Locale.ROOT)).find();
	}

	static List<String> newsKeywords(String symbol, String name) {
		List<String> keywords = new ArrayList<>();
		keywords.add(name);
		keywords.addAll(NEWS_ALIASES.getOrDefault(symbol, List.of()));
		return keywords;
	}

	static String articleUrl(String url) {
		if (!StringUtils.hasText(url) || url.length() > 700) {
			return null;
		}
		try {
			URI uri = URI.create(url.trim());
			if (("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
					&& uri.getHost() != null && uri.getUserInfo() == null
					&& !url.contains("(") && !url.contains(")")) {
				return uri.toASCIIString();
			}
		} catch (IllegalArgumentException ignored) {
			// Some feeds omit or misformat the article URL.
		}
		return null;
	}

	private static String clip(String text, int limit) {
		if (!StringUtils.hasText(text)) {
			return null;
		}
		String trimmed = text.trim();
		return trimmed.length() <= limit ? trimmed : trimmed.substring(0, limit - 1) + "…";
	}
}
