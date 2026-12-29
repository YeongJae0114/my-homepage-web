package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.AiReportDtos.ReportGroup;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.ReportSection;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.SectionFact;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.SectionItem;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.Holding;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.MarketComparison;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.Valuation;
import com.myhome.backend.domain.portfolio.dto.PortfolioNumbers;
import com.myhome.backend.domain.portfolio.service.CandleMetricsCalculator.CandleMetrics;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;

/**
 * Report topics the server fills in without the AI. Each one becomes a tab on the report page and a Discord
 * message of its own. To add a topic, write a method that returns a ReportSection and add it to TOPICS.
 */
@Slf4j
public final class ReportSections {

	record Source(List<Holding> holdings, Map<Long, InstrumentInsightResponse> insights) {
	}

	private static final List<Function<Source, ReportSection>> TOPICS = List.of(ReportSections::numbers);

	private ReportSections() {
	}

	static List<ReportSection> build(Source source) {
		List<ReportSection> sections = new ArrayList<>();
		for (Function<Source, ReportSection> topic : TOPICS) {
			try {
				ReportSection section = topic.apply(source);
				if (!section.items().isEmpty()) {
					sections.add(section);
				}
			} catch (RuntimeException exception) {
				// One broken topic must not cost the owner the whole report.
				log.warn("Skipping a report section: {}", exception.toString());
			}
		}
		return sections;
	}

	private static ReportSection numbers(Source source) {
		List<SectionItem> items = new ArrayList<>();
		Set<Long> seen = new LinkedHashSet<>();
		for (Holding holding : source.holdings()) {
			InstrumentInsightResponse insight = source.insights().get(holding.instrumentId());
			if (!seen.add(holding.instrumentId()) || insight == null || insight.metrics() == null) {
				continue;
			}
			List<SectionFact> facts = stockFacts(insight, holding.tradingCurrency());
			BigDecimal cost = sum(source, holding, Holding::costKrw);
			add(facts, "내 수익률 구성", joined(labeled("주가", percent(PortfolioNumbers.share(sum(source, holding, Holding::priceEffect), cost))),
					labeled("환율", percent(PortfolioNumbers.share(sum(source, holding, Holding::fxEffect), cost)))));
			items.add(new SectionItem(holding.name(), facts));
		}
		return new ReportSection("numbers", "숫자 점검", ReportGroup.MINE, items);
	}

	/** Public figures of a stock, nothing about what the owner holds. metrics must not be null. */
	public static List<SectionFact> stockFacts(InstrumentInsightResponse insight, String currency) {
		CandleMetrics m = insight.metrics();
		List<SectionFact> facts = new ArrayList<>();
		add(facts, "현재가", price(m.latestClose(), currency));
		add(facts, "등락", joined(labeled("1일", percent(m.return1dPct())), labeled("5일", percent(m.return5dPct())),
				labeled("20일", percent(m.return20dPct())), labeled("60일", percent(m.return60dPct()))));
		add(facts, "20일 평균 대비", percent(m.ma20DisparityPct()));
		if (m.high60d() != null && m.low60d() != null) {
			add(facts, "60일 가격 범위", price(m.low60d(), currency) + " ~ " + price(m.high60d(), currency));
		}
		add(facts, "60일 최고가 대비", percent(m.drawdownFromHigh60dPct()));
		MarketComparison market = insight.marketComparison();
		if (market != null) {
			add(facts, "시장 대비 (" + market.benchmark() + ")",
					joined(labeled("20일", points(market.excess20dPct())), labeled("60일", points(market.excess60dPct()))));
		}
		Valuation valuation = insight.valuation();
		if (valuation != null) {
			if (valuation.high52w() != null && valuation.low52w() != null) {
				add(facts, "52주 가격 범위", price(valuation.low52w(), currency) + " ~ " + price(valuation.high52w(), currency));
			}
			add(facts, "52주 위치 (최저 0, 최고 100)", valuation.positionIn52wPct() == null
					? null : valuation.positionIn52wPct().setScale(0, RoundingMode.HALF_UP).toPlainString());
			add(facts, "이익 대비 주가 (PER)", times(valuation.per()));
			add(facts, "자산 대비 주가 (PBR)", times(valuation.pbr()));
		}
		add(facts, "거래량", m.volumeRatio20d() == null ? null : "20일 평균의 " + m.volumeRatio20d().toPlainString() + "배");
		if (insight.investorFlow() != null) {
			var flow = insight.investorFlow();
			add(facts, "순매수" + (flow.date() == null ? "" : " (" + flow.date() + ")"),
					joined(labeled("외국인", signed(flow.foreignerNetBuy())), labeled("기관", signed(flow.institutionNetBuy())),
							labeled("개인", signed(flow.individualNetBuy()))));
		}
		add(facts, "유의사항", insight.warnings() == null ? null : String.join(", ", insight.warnings()));
		return facts;
	}

	/** Totals a stock over every account that holds it; null when an account has no figure, as for won-traded stocks. */
	private static BigDecimal sum(Source source, Holding stock, Function<Holding, BigDecimal> figure) {
		List<BigDecimal> values = source.holdings().stream()
				.filter(holding -> holding.instrumentId().equals(stock.instrumentId())).map(figure).toList();
		return values.contains(null) ? null : values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	private static String points(BigDecimal value) {
		return value == null ? null : percent(value) + "p";
	}

	private static String times(BigDecimal value) {
		return value == null ? null : value.toPlainString() + "배";
	}

	private static void add(List<SectionFact> facts, String label, String value) {
		if (value != null && !value.isBlank()) {
			facts.add(new SectionFact(label, value));
		}
	}

	private static String joined(String... parts) {
		return Stream.of(parts).filter(Objects::nonNull).collect(Collectors.joining(" · "));
	}

	/** The no-break space keeps a label and its value on one line on a phone. */
	private static String labeled(String label, String value) {
		return value == null ? null : label + "\u00a0" + value;
	}

	private static String percent(BigDecimal value) {
		return value == null ? null : (value.signum() > 0 ? "+" : "") + value.toPlainString() + "%";
	}

	private static String signed(BigDecimal value) {
		return value == null ? null : (value.signum() > 0 ? "+" : "") + NumberFormat.getInstance(Locale.KOREA).format(value);
	}

	private static String price(BigDecimal value, String currency) {
		if (value == null) {
			return null;
		}
		NumberFormat format = NumberFormat.getInstance(Locale.KOREA);
		if ("KRW".equals(currency)) {
			return format.format(value.setScale(0, RoundingMode.HALF_UP)) + "원";
		}
		format.setMinimumFractionDigits(2);
		format.setMaximumFractionDigits(2);
		return format.format(value) + ("USD".equals(currency) ? "달러" : " " + currency);
	}
}
