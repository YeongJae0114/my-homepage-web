package com.myhome.backend.domain.portfolio.client;

import jakarta.annotation.PreDestroy;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Fetches public financial RSS feeds separated by market scope:
 * - US Market Briefing: WSJ Markets, WSJ US Business (primary English headlines) + Hankyung Global Market
 * - KR Market Briefing: Hankyung Securities + Hankyung Economy
 * Uses XXE-hardened XML parsing, strict timeouts, per-source quotas, and holding-keyword prioritization.
 */
@Slf4j
@Component
public class MarketNewsRssClient {

	private static final Duration TIMEOUT = Duration.ofSeconds(4);
	private static final Duration LOOKBACK_WINDOW = Duration.ofHours(18);
	private static final Duration STOCK_NEWS_LOOKBACK = Duration.ofHours(24);
	private static final int DEFAULT_MAX_HEADLINES = 14;
	private static final int MAX_STOCK_QUERIES = 6;
	private static final String DEFAULT_GOOGLE_NEWS_SEARCH_URL = "https://news.google.com/rss/search";
	private static final List<String> KR_ETF_PREFIXES = List.of(
			"TIGER ", "KODEX ", "RISE ", "ACE ", "KOACT ", "SOL ", "PLUS ", "KBSTAR ", "HANARO ", "ARIRANG ", "TIMEFOLIO ");

	private static final List<FeedSource> US_FEEDS = List.of(
			new FeedSource("월스트리트저널(시장)", "https://feeds.content.dowjones.io/public/rss/RSSMarketsMain", 5),
			new FeedSource("월스트리트저널(미국기업)", "https://feeds.content.dowjones.io/public/rss/WSJcomUSBusiness", 4),
			new FeedSource("한경 글로벌마켓", "https://www.hankyung.com/feed/international", 5));

	private static final List<FeedSource> KR_FEEDS = List.of(
			new FeedSource("한경 증권", "https://www.hankyung.com/feed/finance", 5),
			new FeedSource("매경 증권", "https://www.mk.co.kr/rss/50200011/", 4),
			new FeedSource("한경 경제", "https://www.hankyung.com/feed/economy", 4));

	private static final List<String> BEARISH_KEYWORDS = List.of(
			// Korean downside / risk / warning signals
			"하락", "급락", "약세", "우려", "경고", "쇼크", "적자", "하향", "순매도", "투매",
			"관세", "제재", "둔화", "위기", "부진", "악재", "차익실현", "경계", "축소", "지연", "리콜", "소송", "폭락",
			// English downside / risk / warning signals
			"drop", "fall", "plunge", "slump", "slide", "tumble", "sink", "warn", "cut", "miss",
			"tariff", "selloff", "sell-off", "downgrade", "risk", "fear", "deficit", "layoff", "probe", "lawsuit", "slowdown", "recession");

	private final RestClient restClient;
	private final List<FeedSource> usFeeds;
	private final List<FeedSource> krFeeds;
	private final String googleNewsSearchUrl;
	private final Clock clock;
	private final ExecutorService fetchExecutor = Executors.newFixedThreadPool(6, runnable -> {
		Thread thread = new Thread(runnable, "portfolio-rss-fetch");
		thread.setDaemon(true);
		return thread;
	});

	@Autowired
	public MarketNewsRssClient() {
		this(RestClient.builder().requestFactory(timeouts(TIMEOUT)).build(), US_FEEDS, KR_FEEDS, DEFAULT_GOOGLE_NEWS_SEARCH_URL, Clock.systemUTC());
	}

	/** Convenience constructor for unit tests using a single list of feeds. */
	public MarketNewsRssClient(RestClient restClient, List<FeedSource> feeds, Clock clock) {
		this(restClient, feeds, feeds, DEFAULT_GOOGLE_NEWS_SEARCH_URL, clock);
	}

	public MarketNewsRssClient(RestClient restClient, List<FeedSource> usFeeds, List<FeedSource> krFeeds, Clock clock) {
		this(restClient, usFeeds, krFeeds, DEFAULT_GOOGLE_NEWS_SEARCH_URL, clock);
	}

	MarketNewsRssClient(
			RestClient restClient,
			List<FeedSource> usFeeds,
			List<FeedSource> krFeeds,
			String googleNewsSearchUrl,
			Clock clock
	) {
		this.restClient = restClient;
		this.usFeeds = usFeeds;
		this.krFeeds = krFeeds;
		this.googleNewsSearchUrl = googleNewsSearchUrl;
		this.clock = clock;
	}

	@PreDestroy
	void shutdown() {
		fetchExecutor.shutdownNow();
	}

	/** Fetches balanced overnight US/global market headlines (WSJ Markets/Business + Hankyung Global). */
	public List<NewsHeadline> fetchUsMarketHeadlines(Collection<String> holdingKeywords) {
		return fetchFromFeeds(usFeeds, holdingKeywords, 12);
	}

	/** Fetches Korean market & macro headlines (Hankyung Securities + Hankyung Economy). */
	public List<NewsHeadline> fetchKrMarketHeadlines(Collection<String> holdingKeywords) {
		return fetchFromFeeds(krFeeds, holdingKeywords, 10);
	}

	/** Backwards-compatible alias delegating to US/overnight feeds. */
	public List<NewsHeadline> fetchOvernightHeadlines(Collection<String> holdingKeywords) {
		return fetchFromFeeds(usFeeds, holdingKeywords, DEFAULT_MAX_HEADLINES);
	}

	/**
	 * Fetches targeted per-stock news via Google News RSS search for top-traded movers, holdings, and watchlist stocks
	 * so market spotlights and holding diagnoses have concrete news evidence instead of generic fallbacks.
	 */
	public List<NewsHeadline> fetchStockSpecificHeadlines(List<StockNewsQuery> queries, int maxPerStock, int maxTotal) {
		if (queries == null || queries.isEmpty() || maxPerStock <= 0 || maxTotal <= 0 || !StringUtils.hasText(googleNewsSearchUrl)) {
			return List.of();
		}
		Instant cutoff = clock.instant().minus(STOCK_NEWS_LOOKBACK);
		List<FeedSource> stockFeeds = new ArrayList<>();
		Set<String> seenQueryKeys = new LinkedHashSet<>();
		for (StockNewsQuery query : queries) {
			if (stockFeeds.size() >= MAX_STOCK_QUERIES || query == null) {
				continue;
			}
			String searchTerm = buildStockSearchTerm(query);
			if (!StringUtils.hasText(searchTerm) || !seenQueryKeys.add(searchTerm.toLowerCase(Locale.ROOT))) {
				continue;
			}
			String encoded = URLEncoder.encode(searchTerm, StandardCharsets.UTF_8);
			String localeParams = query.domestic() ? "&hl=ko&gl=KR&ceid=KR:ko" : "&hl=en-US&gl=US&ceid=US:en";
			String url = googleNewsSearchUrl + "?q=" + encoded + localeParams;
			String fallbackLabel = "종목뉴스(" + (StringUtils.hasText(query.name()) ? query.name() : query.symbol()) + ")";
			stockFeeds.add(new FeedSource(fallbackLabel, url, maxPerStock));
		}
		if (stockFeeds.isEmpty()) {
			return List.of();
		}

		List<FeedFuture> futures = stockFeeds.stream()
				.map(feed -> new FeedFuture(feed, CompletableFuture.supplyAsync(() -> fetchSingleFeed(feed, cutoff), fetchExecutor)))
				.toList();

		List<NewsHeadline> collected = new ArrayList<>();
		Set<String> seenTitles = new LinkedHashSet<>();
		for (FeedFuture pair : futures) {
			if (collected.size() >= maxTotal) {
				pair.future().cancel(true);
				continue;
			}
			List<NewsHeadline> parsed;
			try {
				parsed = pair.future().get(TIMEOUT.toMillis() + 1000L, TimeUnit.MILLISECONDS);
			} catch (Exception exception) {
				pair.future().cancel(true);
				log.debug("Stock news feed '{}' timed out or failed: {}", pair.feed().name(), exception.getMessage());
				continue;
			}
			int addedForStock = 0;
			for (NewsHeadline item : parsed) {
				if (addedForStock >= maxPerStock || collected.size() >= maxTotal) {
					break;
				}
				String dedupKey = item.title().replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
				if (seenTitles.add(dedupKey)) {
					collected.add(item);
					addedForStock++;
				}
			}
		}
		return collected;
	}

	static String buildStockSearchTerm(StockNewsQuery query) {
		if (query.domestic()) {
			String name = query.name() == null ? "" : query.name().trim();
			String upper = name.toUpperCase(Locale.ROOT);
			for (String prefix : KR_ETF_PREFIXES) {
				if (upper.startsWith(prefix)) {
					name = name.substring(prefix.length()).trim();
					break;
				}
			}
			name = name.replace("액티브", "").trim();
			if (!StringUtils.hasText(name)) {
				return "";
			}
			return name + " 주가 when:1d";
		}
		String symbol = query.symbol() == null ? "" : query.symbol().trim().toUpperCase(Locale.ROOT);
		if (!StringUtils.hasText(symbol)) {
			return "";
		}
		return symbol + " stock when:1d";
	}

	private List<NewsHeadline> fetchFromFeeds(List<FeedSource> targetFeeds, Collection<String> holdingKeywords, int maxTotal) {
		Instant cutoff = clock.instant().minus(LOOKBACK_WINDOW);
		List<String> normalizedKeywords = normalizeKeywords(holdingKeywords);

		// Fetch all RSS feeds in parallel so a single slow feed does not add linearly to total latency.
		List<FeedFuture> futures = targetFeeds.stream()
				.map(feed -> new FeedFuture(feed, CompletableFuture.supplyAsync(() -> fetchSingleFeed(feed, cutoff), fetchExecutor)))
				.toList();

		List<ScoredHeadline> collected = new ArrayList<>();
		Set<String> seenTitles = new LinkedHashSet<>();

		for (FeedFuture pair : futures) {
			List<NewsHeadline> parsed;
			try {
				parsed = pair.future().get(TIMEOUT.toMillis() + 1000L, TimeUnit.MILLISECONDS);
			} catch (Exception exception) {
				pair.future().cancel(true);
				log.debug("RSS feed '{}' timed out or failed: {}", pair.feed().name(), exception.getMessage());
				continue;
			}
			List<ScoredHeadline> feedCandidates = new ArrayList<>();
			for (NewsHeadline item : parsed) {
				String dedupKey = item.title().replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
				if (seenTitles.add(dedupKey)) {
					boolean matched = matchesKeywords(item, normalizedKeywords);
					boolean bearish = isBearishHeadline(item);
					feedCandidates.add(new ScoredHeadline(item, matched, bearish));
				}
			}
			int perFeedLimit = pair.feed().maxItems() > 0 ? pair.feed().maxItems() : maxTotal;
			selectBalancedHeadlines(feedCandidates, perFeedLimit).forEach(collected::add);
		}

		return selectBalancedHeadlines(collected, maxTotal).stream()
				.map(ScoredHeadline::headline)
				.toList();
	}

	/**
	 * Balances three quotas so briefings never skew toward only owned holdings or only upbeat news:
	 * 1) Guaranteed bearish/downside risk quota (~35%, min 3 when available)
	 * 2) Guaranteed non-holding broad market spotlight quota (~35%)
	 * 3) Remaining slots ordered by holding match and recency.
	 */
	private static List<ScoredHeadline> selectBalancedHeadlines(List<ScoredHeadline> pool, int limit) {
		if (pool.size() <= limit) {
			List<ScoredHeadline> copy = new ArrayList<>(pool);
			copy.sort(scoredOrder());
			return copy;
		}
		List<ScoredHeadline> sortedByRecency = new ArrayList<>(pool);
		sortedByRecency.sort(recencyOrder());

		List<ScoredHeadline> selected = new ArrayList<>(limit);
		Set<NewsHeadline> chosen = new LinkedHashSet<>();

		int bearishQuota = Math.max(2, Math.min(4, (limit + 2) / 3));
		for (ScoredHeadline cand : sortedByRecency) {
			if (selected.size() >= bearishQuota) {
				break;
			}
			if (cand.bearish() && chosen.add(cand.headline())) {
				selected.add(cand);
			}
		}

		int marketWideQuota = Math.max(2, limit / 3);
		int marketWideAdded = 0;
		for (ScoredHeadline cand : sortedByRecency) {
			if (marketWideAdded >= marketWideQuota || selected.size() >= limit) {
				break;
			}
			if (!cand.holdingMatched() && chosen.add(cand.headline())) {
				selected.add(cand);
				marketWideAdded++;
			}
		}

		List<ScoredHeadline> byRelevance = new ArrayList<>(pool);
		byRelevance.sort(scoredOrder());
		for (ScoredHeadline cand : byRelevance) {
			if (selected.size() >= limit) {
				break;
			}
			if (chosen.add(cand.headline())) {
				selected.add(cand);
			}
		}
		return selected;
	}

	public static boolean isBearishHeadline(NewsHeadline headline) {
		if (headline == null) {
			return false;
		}
		String haystack = ((headline.title() == null ? "" : headline.title()) + " "
				+ (headline.summary() == null ? "" : headline.summary())).toLowerCase(Locale.ROOT);
		for (String kw : BEARISH_KEYWORDS) {
			if (haystack.contains(kw)) {
				return true;
			}
		}
		return false;
	}

	private List<NewsHeadline> fetchSingleFeed(FeedSource feed, Instant cutoff) {
		try {
			byte[] xmlBytes = restClient.get()
					.uri(URI.create(feed.url()))
					.header(HttpHeaders.USER_AGENT, "Mozilla/5.0 (compatible; MyHomepagePortfolioBot/1.0)")
					.retrieve()
					.body(byte[].class);
			return parseRssXml(feed.name(), xmlBytes, cutoff);
		} catch (RuntimeException exception) {
			log.debug("RSS feed '{}' unavailable: {}", feed.name(), exception.getMessage());
			return List.of();
		}
	}

	private static Comparator<ScoredHeadline> scoredOrder() {
		return Comparator
				.comparing(ScoredHeadline::holdingMatched).reversed()
				.thenComparing(recencyOrder());
	}

	private static Comparator<ScoredHeadline> recencyOrder() {
		return Comparator.comparing(
				s -> s.headline().publishedAt() == null ? Instant.EPOCH : s.headline().publishedAt(),
				Comparator.reverseOrder());
	}

	static List<NewsHeadline> parseRssXml(String sourceName, byte[] xmlBytes, Instant cutoff) {
		if (xmlBytes == null || xmlBytes.length == 0) {
			return List.of();
		}
		try {
			DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
			factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
			factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
			factory.setXIncludeAware(false);
			factory.setExpandEntityReferences(false);

			DocumentBuilder builder = factory.newDocumentBuilder();
			Document doc = builder.parse(new ByteArrayInputStream(xmlBytes));
			NodeList items = doc.getElementsByTagName("item");

			List<NewsHeadline> results = new ArrayList<>();
			for (int i = 0; i < Math.min(items.getLength(), 20); i++) {
				Node node = items.item(i);
				if (!(node instanceof Element element)) {
					continue;
				}
				String title = cleanText(childText(element, "title"), 160);
				if (!StringUtils.hasText(title)) {
					continue;
				}
				String itemPublisher = cleanText(childText(element, "source"), 40);
				String effectiveSource = StringUtils.hasText(itemPublisher) ? itemPublisher : sourceName;
				if (StringUtils.hasText(itemPublisher)) {
					String trailing = " - " + itemPublisher;
					if (title.endsWith(trailing) && title.length() > trailing.length() + 4) {
						title = title.substring(0, title.length() - trailing.length()).trim();
					}
				}
				Instant pubInstant = parsePubDate(childText(element, "pubDate"));
				if (pubInstant != null && cutoff != null && pubInstant.isBefore(cutoff)) {
					continue;
				}
				String summary = cleanText(childText(element, "description"), 280);
				results.add(new NewsHeadline(effectiveSource, title, summary, pubInstant, webLink(childText(element, "link"))));
			}
			return results;
		} catch (Exception exception) {
			log.debug("RSS XML parse failed for {}: {}", sourceName, exception.getMessage());
			return List.of();
		}
	}

	/** The link is shown to the owner as a clickable source, so only web addresses pass. */
	private static String webLink(String raw) {
		String link = raw == null ? "" : raw.trim();
		return link.matches("https?://\\S{1,500}") ? link : null;
	}

	private static String childText(Element parent, String tagName) {
		NodeList list = parent.getElementsByTagName(tagName);
		if (list.getLength() == 0 || list.item(0) == null) {
			return null;
		}
		return list.item(0).getTextContent();
	}

	private static String cleanText(String raw, int maxLen) {
		if (!StringUtils.hasText(raw)) {
			return "";
		}
		String stripped = raw
				.replaceAll("<[^>]+>", " ")
				.replace("&quot;", "\"")
				.replace("&apos;", "'")
				.replace("&#39;", "'")
				.replace("&amp;", "&")
				.replace("&lt;", "<")
				.replace("&gt;", ">")
				.replace("&nbsp;", " ")
				.replaceAll("\\s+", " ")
				.trim();
		if (stripped.length() <= maxLen) {
			return stripped;
		}
		return stripped.substring(0, maxLen - 1) + "…";
	}

	private static Instant parsePubDate(String raw) {
		if (!StringUtils.hasText(raw)) {
			return null;
		}
		String trimmed = raw.trim();
		try {
			return ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
		} catch (RuntimeException ignored) {
			try {
				return ZonedDateTime.parse(trimmed).toInstant();
			} catch (RuntimeException ignored2) {
				return null;
			}
		}
	}

	private static List<String> normalizeKeywords(Collection<String> raw) {
		if (raw == null || raw.isEmpty()) {
			return List.of();
		}
		Set<String> tokens = new LinkedHashSet<>();
		for (String item : raw) {
			if (!StringUtils.hasText(item)) {
				continue;
			}
			String fullLower = item.trim().toLowerCase(Locale.ROOT);
			// Cross-language hints so Korean holdings also prioritize relevant WSJ English headlines.
			if (fullLower.contains("현대차")) {
				tokens.add("hyundai");
				tokens.add("auto");
			}
			if (fullLower.contains("s&p")) {
				tokens.add("s&p");
				tokens.add("fed");
			}
			if (fullLower.contains("로봇") || fullLower.contains("피지컬")) {
				tokens.add("robot");
				tokens.add("humanoid");
				tokens.add("nvidia");
			}
			if (fullLower.contains("국고채") || fullLower.contains("채권")) {
				tokens.add("treasury");
				tokens.add("bond");
				tokens.add("금리");
			}
			for (String part : fullLower.split("[\\s/()]+")) {
				String lower = part.trim();
				if (lower.length() >= 2 && !Set.of("etf", "tiger", "kodex", "rise", "ace", "koact", "액티브").contains(lower)) {
					tokens.add(lower);
				}
			}
		}
		return List.copyOf(tokens);
	}

	private static boolean matchesKeywords(NewsHeadline headline, List<String> keywords) {
		if (keywords.isEmpty()) {
			return false;
		}
		String haystack = (headline.title() + " " + headline.summary()).toLowerCase(Locale.ROOT);
		return keywords.stream().anyMatch(haystack::contains);
	}

	private static SimpleClientHttpRequestFactory timeouts(Duration timeout) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(timeout);
		factory.setReadTimeout(timeout);
		return factory;
	}

	public record FeedSource(String name, String url, int maxItems) {
		public FeedSource(String name, String url) {
			this(name, url, 10);
		}
	}

	public record StockNewsQuery(String symbol, String name, boolean domestic) {
	}

	public record NewsHeadline(String source, String title, String summary, Instant publishedAt, String url) {
		public NewsHeadline(String source, String title, String summary, Instant publishedAt) {
			this(source, title, summary, publishedAt, null);
		}

	}

	private record FeedFuture(FeedSource feed, CompletableFuture<List<NewsHeadline>> future) {
	}

	private record ScoredHeadline(NewsHeadline headline, boolean holdingMatched, boolean bearish) {
	}
}
