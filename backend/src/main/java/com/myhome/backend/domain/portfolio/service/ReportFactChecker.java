package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.AiReportDtos.BriefingSource;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.HoldingAnalysis;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.MarketSpotlight;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.OpinionResult;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.ReportSection;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.RiskAlert;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.StructuredReportContent;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.WatchlistSignal;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.util.StringUtils;

/**
 * Compares an AI report with the data it was given and removes what that data does not support:
 * unknown stocks, alerts without evidence, and sentences with a percentage that is not in the input.
 * ponytail: checks percentages only. Won amounts, prices, and the meaning of a cited headline are not verified.
 */
final class ReportFactChecker {

	static final List<String> HEADLINE_KEYS =
			List.of("brandNewHeadlines", "brandNewKrHeadlines", "weeklyHeadlines", "ongoingFollowUpHeadlines");
	static final String NO_REASON = "확인된 이유 없음";

	private static final Pattern PERCENT = Pattern.compile("([+\\-−]?)(\\d[\\d,]*(?:\\.\\d+)?)\\s*(?:%|퍼센트)(?!\\s*(?:p|P|포인트))");
	private static final String SENTENCE_END = "(?<=[.!?])\\s+";
	/** The lookbehind keeps "국내 자산" out. */
	private static final Pattern ABOUT_ME = Pattern.compile(
			"(?<![가-힣])내 (?:계좌|포트폴리오|보유|자산|수익|관심)|보유하신|보유 종목|보유 중인|관심 ?종목|관심주");
	/** Rules the prompt itself mentions: pension limit 70%, safe assets 30%, and the trivial 0 and 100. */
	private static final List<BigDecimal> ALWAYS_ALLOWED =
			List.of(BigDecimal.ZERO, BigDecimal.valueOf(30), BigDecimal.valueOf(70), BigDecimal.valueOf(100));

	private final Map<String, Map<?, ?>> headlines = new LinkedHashMap<>();
	private final Map<String, Map<?, ?>> quotes = new LinkedHashMap<>();
	private final List<BigDecimal> signedNumbers = new ArrayList<>();
	private final List<BigDecimal> unsignedNumbers = new ArrayList<>(ALWAYS_ALLOWED);
	private int removed;

	private ReportFactChecker(Map<String, Object> input) {
		for (String key : HEADLINE_KEYS) {
			rows(input, key).forEach(row -> headlines.put(String.valueOf(row.get("id")), row));
		}
		collect(input);
	}

	/** opinionResults and sections come from the server, so they are attached unchecked. */
	static StructuredReportContent check(StructuredReportContent content, Map<String, Object> input,
			List<OpinionResult> opinionResults, List<ReportSection> sections) {
		return new ReportFactChecker(input).run(content, input, opinionResults, sections);
	}

	private StructuredReportContent run(StructuredReportContent content, Map<String, Object> input,
			List<OpinionResult> opinionResults, List<ReportSection> sections) {
		List<String> mine = new ArrayList<>();
		String mySummary = clean(content.mySummary());
		if (!mySummary.isEmpty()) {
			mine.add(mySummary);
		}
		String summary = marketOnly(clean(content.overallSummary()), mine);
		String headline = clean(content.headline());
		if (headline.isEmpty()) {
			headline = summary.isEmpty() ? "시장 요약" : summary.split("(?<=[.!?])\\s")[0];
			headline = headline.length() > 100 ? headline.substring(0, 99) + "…" : headline;
		}
		List<Map<?, ?>> holdings = rows(input, "holdings", "myHoldings");
		List<Map<?, ?>> watchlist = rows(input, "myWatchlist");
		List<Map<?, ?>> movers = rows(input, "krSectorLeaders", "krTopTraded", "usSectorLeaders", "usTopTraded");
		String marketContext = marketOnly(clean(content.marketContext()), mine);
		String ongoing = marketOnly(clean(content.ongoingContextSummary()), mine);
		String easySummary = marketOnly(clean(content.finalEasySummary()), mine);
		return new StructuredReportContent(
				headline,
				summary,
				marketContext,
				ongoing,
				easySummary,
				each(content.riskAlerts(), this::alert),
				each(content.holdingAnalyses(), item -> holding(item, holdings)),
				each(content.watchlistSignals(), item -> watch(item, watchlist)),
				each(content.marketSpotlights(), item -> spotlight(item, movers)),
				each(content.actionChecklist(), item -> blankToNull(clean(item))),
				content.directionalBriefings(),
				removed,
				opinionResults,
				sections,
				String.join("\n", mine));
	}

	/** The AI is told to keep the account out of the market part. A sentence that slips through is moved, not lost. */
	private static String marketOnly(String text, List<String> mine) {
		List<String> lines = new ArrayList<>();
		for (String line : text.split("\n")) {
			List<String> kept = new ArrayList<>();
			for (String sentence : line.split(SENTENCE_END)) {
				(ABOUT_ME.matcher(sentence).find() ? mine : kept).add(sentence);
			}
			if (!kept.isEmpty()) {
				lines.add(String.join(" ", kept));
			}
		}
		return String.join("\n", lines).trim();
	}

	private RiskAlert alert(RiskAlert item) {
		List<BriefingSource> sources = sources(item.evidenceIds(), true);
		String title = clean(item.title());
		String detail = clean(item.detail());
		if (sources.isEmpty() || title.isEmpty() || detail.isEmpty()) {
			return null;
		}
		return new RiskAlert(item.severity(), item.sentiment(), title, detail, List.of(), sources);
	}

	private HoldingAnalysis holding(HoldingAnalysis item, List<Map<?, ?>> holdings) {
		Map<?, ?> row = find(holdings, item.symbol(), item.name());
		String summary = clean(item.summary());
		return row == null || summary.isEmpty() ? null : new HoldingAnalysis(
				text(row, "symbol"), text(row, "name"), item.stance(), summary, clean(item.watchPoint()));
	}

	private WatchlistSignal watch(WatchlistSignal item, List<Map<?, ?>> watchlist) {
		Map<?, ?> row = find(watchlist, item.symbol(), item.name());
		String summary = clean(item.summary());
		return row == null || summary.isEmpty() ? null : new WatchlistSignal(
				text(row, "symbol"), text(row, "name"), item.stance(), summary, clean(item.actionNote()));
	}

	/** Name, sector, and change come from the quotes; the AI only explains, and only when a headline backs it. */
	private MarketSpotlight spotlight(MarketSpotlight item, List<Map<?, ?>> movers) {
		Map<?, ?> row = find(movers, item.symbol(), item.name());
		if (row == null) {
			return null;
		}
		List<BriefingSource> sources = sources(item.evidenceIds(), false);
		String reason = sources.isEmpty() ? "" : clean(item.whyHot());
		return new MarketSpotlight(text(row, "symbol"), text(row, "name"), text(row, "sector"), item.sentiment(),
				change(row), reason.isEmpty() ? NO_REASON : reason, clean(item.relationToMe()), List.of(),
				reason.isEmpty() ? List.of() : sources);
	}

	private List<BriefingSource> sources(List<String> evidenceIds, boolean allowQuotes) {
		List<BriefingSource> sources = new ArrayList<>();
		for (String id : evidenceIds == null ? List.<String>of() : evidenceIds) {
			Map<?, ?> headline = headlines.get(id);
			if (headline != null) {
				sources.add(new BriefingSource(text(headline, "source"), text(headline, "title"),
						blankToNull(text(headline, "url")), time(text(headline, "publishedAt"))));
			} else if (allowQuotes && id != null && quotes.containsKey(id)) {
				Map<?, ?> quote = quotes.get(id);
				sources.add(new BriefingSource("시세", (text(quote, "name").isEmpty() ? text(quote, "label") : text(quote, "name"))
						+ " " + change(quote), null, null));
			}
		}
		return sources;
	}

	/** Drops each sentence whose percentage is not in the input, and keeps line breaks. */
	private String clean(String text) {
		if (!StringUtils.hasText(text)) {
			return "";
		}
		List<String> lines = new ArrayList<>();
		for (String line : text.trim().split("\\R")) {
			List<String> kept = new ArrayList<>();
			for (String sentence : line.trim().split(SENTENCE_END)) {
				if (percentagesKnown(sentence)) {
					kept.add(sentence);
				} else {
					removed++;
				}
			}
			if (!kept.isEmpty()) {
				lines.add(String.join(" ", kept));
			}
		}
		return String.join("\n", lines).trim();
	}

	private boolean percentagesKnown(String sentence) {
		Matcher matcher = PERCENT.matcher(sentence);
		while (matcher.find()) {
			BigDecimal value = new BigDecimal(matcher.group(2).replace(",", ""));
			// "3-5%" and "2026-12%" style hyphens are separators, not minus signs.
			boolean signed = !matcher.group(1).isEmpty()
					&& (matcher.start() == 0 || !Character.isDigit(sentence.charAt(matcher.start() - 1)));
			BigDecimal wanted = signed && !"+".equals(matcher.group(1)) ? value.negate() : value;
			boolean known = unsignedNumbers.stream().anyMatch(number -> sameWhenRounded(number.abs(), value))
					|| signedNumbers.stream().anyMatch(number -> signed
							? sameWhenRounded(number, wanted)
							: sameWhenRounded(number.abs(), value));
			if (!known) {
				return false;
			}
		}
		return true;
	}

	private static boolean sameWhenRounded(BigDecimal known, BigDecimal written) {
		return known.setScale(written.scale(), RoundingMode.HALF_UP).compareTo(written) == 0
				|| known.setScale(written.scale(), RoundingMode.DOWN).compareTo(written) == 0;
	}

	private void collect(Object node) {
		if (node instanceof Map<?, ?> map) {
			if (map.get("symbol") != null && (map.get("dailyChangePct") != null || map.get("weeklyChangePct") != null)) {
				quotes.putIfAbsent(text(map, "symbol"), map);
			}
			map.forEach((key, value) -> {
				if (!"url".equals(key)) {
					collect(value);
				}
			});
		} else if (node instanceof List<?> list) {
			list.forEach(this::collect);
		} else if (node instanceof Number number) {
			signedNumbers.add(new BigDecimal(number.toString()));
		} else if (node instanceof String text) {
			Matcher matcher = PERCENT.matcher(text);
			while (matcher.find()) {
				unsignedNumbers.add(new BigDecimal(matcher.group(2).replace(",", "")));
			}
		}
	}

	private static String change(Map<?, ?> row) {
		boolean weekly = row.get("dailyChangePct") == null;
		Object value = weekly ? row.get("weeklyChangePct") : row.get("dailyChangePct");
		if (value == null) {
			return "";
		}
		BigDecimal pct = new BigDecimal(value.toString()).setScale(2, RoundingMode.HALF_UP);
		return "%s %s%s%%".formatted(weekly ? "한 주" : "하루", pct.signum() > 0 ? "+" : "", pct.toPlainString());
	}

	private static Map<?, ?> find(List<Map<?, ?>> rows, String symbol, String name) {
		return rows.stream().filter(row -> text(row, "symbol").equalsIgnoreCase(symbol == null ? "" : symbol.trim())).findFirst()
				.orElseGet(() -> rows.stream().filter(row -> text(row, "name").equals(name)).findFirst().orElse(null));
	}

	private static List<Map<?, ?>> rows(Map<String, Object> input, String... keys) {
		List<Map<?, ?>> rows = new ArrayList<>();
		for (String key : keys) {
			for (Object row : input.get(key) instanceof List<?> list ? list : List.of()) {
				if (row instanceof Map<?, ?> map) {
					rows.add(map);
				}
			}
		}
		return rows;
	}

	private <T> List<T> each(List<T> items, UnaryOperator<T> check) {
		List<T> kept = new ArrayList<>();
		for (T item : items == null ? List.<T>of() : items) {
			if (item == null) {
				continue;
			}
			int before = removed;
			T checked = check.apply(item);
			if (checked != null) {
				kept.add(checked);
			} else {
				// One dropped item counts once, however many of its sentences failed.
				removed = before + 1;
			}
		}
		return kept;
	}

	private static String text(Map<?, ?> row, String key) {
		return Objects.toString(row.get(key), "");
	}

	private static String blankToNull(String value) {
		return StringUtils.hasText(value) ? value : null;
	}

	private static OffsetDateTime time(String value) {
		try {
			return OffsetDateTime.parse(value);
		} catch (DateTimeParseException exception) {
			return null;
		}
	}
}
