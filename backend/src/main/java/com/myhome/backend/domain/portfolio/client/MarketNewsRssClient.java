package com.myhome.backend.domain.portfolio.client;

import java.io.ByteArrayInputStream;
import java.net.URI;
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
 * Fetches public financial RSS feeds (Hankyung International/Finance, MK Securities)
 * for the weekday morning commute market briefing. Uses XXE-hardened XML parsing and strict timeouts;
 * individual feed failures degrade gracefully without interrupting briefing generation.
 */
@Slf4j
@Component
public class MarketNewsRssClient {

	private static final Duration TIMEOUT = Duration.ofSeconds(4);
	private static final Duration LOOKBACK_WINDOW = Duration.ofHours(18);
	private static final int MAX_HEADLINES = 22;
	private static final List<FeedSource> DEFAULT_FEEDS = List.of(
			new FeedSource("한경 글로벌마켓", "https://www.hankyung.com/feed/international"),
			new FeedSource("한경 증권", "https://www.hankyung.com/feed/finance"),
			new FeedSource("매경 증권", "https://www.mk.co.kr/rss/50200011/"));

	private final RestClient restClient;
	private final List<FeedSource> feeds;
	private final Clock clock;

	@Autowired
	public MarketNewsRssClient() {
		this(RestClient.builder().requestFactory(timeouts(TIMEOUT)).build(), DEFAULT_FEEDS, Clock.systemUTC());
	}

	public MarketNewsRssClient(RestClient restClient, List<FeedSource> feeds, Clock clock) {
		this.restClient = restClient;
		this.feeds = feeds;
		this.clock = clock;
	}

	public List<NewsHeadline> fetchOvernightHeadlines(Collection<String> holdingKeywords) {
		Instant cutoff = clock.instant().minus(LOOKBACK_WINDOW);
		List<String> normalizedKeywords = normalizeKeywords(holdingKeywords);
		List<ScoredHeadline> collected = new ArrayList<>();
		Set<String> seenTitles = new LinkedHashSet<>();

		for (FeedSource feed : feeds) {
			try {
				byte[] xmlBytes = restClient.get()
						.uri(URI.create(feed.url()))
						.header(HttpHeaders.USER_AGENT, "Mozilla/5.0 (compatible; MyHomepagePortfolioBot/1.0)")
						.retrieve()
						.body(byte[].class);
				List<NewsHeadline> parsed = parseRssXml(feed.name(), xmlBytes, cutoff);
				for (NewsHeadline item : parsed) {
					String dedupKey = item.title().replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
					if (seenTitles.add(dedupKey)) {
						boolean matched = matchesKeywords(item, normalizedKeywords);
						collected.add(new ScoredHeadline(item, matched));
					}
				}
			} catch (RuntimeException exception) {
				log.debug("RSS feed '{}' unavailable: {}", feed.name(), exception.getMessage());
			}
		}

		return collected.stream()
				.sorted(Comparator
						.comparing(ScoredHeadline::holdingMatched).reversed()
						.thenComparing(s -> s.headline().publishedAt() == null ? Instant.EPOCH : s.headline().publishedAt(),
								Comparator.reverseOrder()))
				.limit(MAX_HEADLINES)
				.map(ScoredHeadline::headline)
				.toList();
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
				Instant pubInstant = parsePubDate(childText(element, "pubDate"));
				if (pubInstant != null && cutoff != null && pubInstant.isBefore(cutoff)) {
					continue;
				}
				String summary = cleanText(childText(element, "description"), 200);
				results.add(new NewsHeadline(sourceName, title, summary, pubInstant));
			}
			return results;
		} catch (Exception exception) {
			log.debug("RSS XML parse failed for {}: {}", sourceName, exception.getMessage());
			return List.of();
		}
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
			for (String part : item.trim().split("[\\s/()]+")) {
				String lower = part.trim().toLowerCase(Locale.ROOT);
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

	public record FeedSource(String name, String url) {
	}

	public record NewsHeadline(String source, String title, String summary, Instant publishedAt) {
	}

	private record ScoredHeadline(NewsHeadline headline, boolean holdingMatched) {
	}
}
