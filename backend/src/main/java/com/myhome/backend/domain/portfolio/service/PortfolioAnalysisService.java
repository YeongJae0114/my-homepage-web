package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.MarketComparison;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.Valuation;
import com.myhome.backend.domain.portfolio.dto.PortfolioNumbers;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction.TransactionType;
import com.myhome.backend.domain.portfolio.entity.Price;
import com.myhome.backend.domain.portfolio.service.CandleMetricsCalculator.CandleMetrics;
import com.myhome.backend.domain.portfolio.service.InstrumentInsightService.IndexHistory;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.HoldingValue;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.Inputs;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * One readable page per held stock: is it expensive, did it beat the market, why was it bought. Facts only, as
 * "name: value" lines that a person and a program can both read. Not transactional: it waits for broker calls.
 */
@Service
@RequiredArgsConstructor
public class PortfolioAnalysisService {

	private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
	private static final String NONE = "없음";

	private final PortfolioDataLoader dataLoader;
	private final InstrumentInsightService insightService;

	private record Stock(Instrument instrument, List<HoldingValue> holdings, List<LedgerTransaction> trades) {

		BigDecimal sum(Function<HoldingValue, BigDecimal> figure) {
			return holdings.stream().map(figure).reduce(BigDecimal.ZERO, BigDecimal::add);
		}

		BigDecimal value() {
			return sum(holding -> holding.valuation().marketValueKrw());
		}

		BigDecimal cost() {
			return sum(holding -> holding.position().costKrw());
		}
	}

	private record Comparison(String index, MarketTwin.Result result, String missing) {
	}

	/** Lines for {@link ExportPdf#writeDocument}. */
	public List<String> stocks() {
		ZonedDateTime at = ZonedDateTime.now(ZONE);
		Inputs inputs = dataLoader.load();
		List<Stock> stocks = heldStocks(inputs, at.toLocalDate());
		LocalDate from = stocks.stream().flatMap(stock -> stock.trades().stream()).map(LedgerTransaction::getTradeDate)
				.min(Comparator.naturalOrder()).orElse(at.toLocalDate());

		List<String> summary = new ArrayList<>();
		List<String> pages = new ArrayList<>();
		MarketTwin.Result total = null;
		int compared = 0;
		for (Stock stock : stocks) {
			InstrumentInsightResponse insight = insightService.getInsight(stock.instrument().getId());
			Comparison comparison = compare(inputs, stock, from);
			if (comparison.result() != null) {
				total = total == null ? comparison.result() : total.plus(comparison.result());
				compared++;
			}
			summary.add("%d. %s: 수익률 %s, 시장 대비 %s, 1년 가격 위치 %s, PER %s".formatted(
					summary.size() + 1, stock.instrument().getName(), signed(rate(stock.value(), stock.cost()), "%"),
					comparison.result() == null ? NONE : signed(gap(comparison.result()), "%p"),
					insight.valuation() == null ? NONE : text(insight.valuation().positionIn52wPct(), ""),
					insight.valuation() == null ? NONE : text(insight.valuation().per(), "배")));
			pages.addAll(page(summary.size(), stock, insight, comparison));
		}

		List<String> lines = new ArrayList<>(List.of(
				"# 내 종목 분석",
				"만든 시각: " + DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(at) + " KST",
				"보기 쉽게 반올림했습니다. 정확한 값은 '내 투자 데이터 PDF'에 있습니다."));
		lines.add("## 한눈에 보기");
		lines.addAll(summary.isEmpty() ? List.of("보유한 종목이 없습니다.") : summary);
		if (total != null) {
			lines.add("## 합쳐서 시장보다 잘했나 (비교할 수 있는 %d종목 / 전체 %d종목)".formatted(compared, stocks.size()));
			lines.addAll(comparisonLines(total, "각 종목의 비교 지수"));
		}
		lines.addAll(List.of(
				"## 읽는 법",
				"PER: 주가가 1년 이익의 몇 배인지입니다. 낮을수록 이익에 비해 쌉니다. 이익이 없거나 ETF이면 '없음'일 수 있습니다.",
				"PBR: 주가가 회사 순자산의 몇 배인지입니다.",
				"1년 가격 위치: 0은 최근 1년 최저가, 100은 최고가입니다. 높다고 꼭 비싼 것은 아닙니다.",
				"업종마다 보통 수준이 다릅니다. 이 파일에는 업종 평균이 없으니 PER과 PBR은 같은 업종의 회사와 비교하세요.",
				"시장 대비: 내가 산 날마다 같은 돈으로 지수 ETF를 샀을 때와 비교한 차이입니다. 팔 때는 같은 비율로 판 것으로 봅니다. 분배금과 배당은 양쪽 모두 뺐습니다.",
				"기초잔고: 실제로 산 날을 모르기 때문에 등록한 날의 가격부터 비교합니다. 그래서 시장 비교의 수익률은 내 평단 기준 수익률과 다를 수 있습니다.",
				"없음: 값을 받지 못했거나 계산할 수 없다는 뜻입니다."));
		lines.addAll(pages);
		return lines;
	}

	private static List<Stock> heldStocks(Inputs inputs, LocalDate today) {
		Map<Long, List<LedgerTransaction>> trades = inputs.transactions().stream()
				.filter(trade -> trade.getInstrumentId() != null && trade.getType() != TransactionType.DIVIDEND
						&& !trade.getTradeDate().isAfter(today))
				.collect(Collectors.groupingBy(LedgerTransaction::getInstrumentId));
		Map<Long, List<HoldingValue>> held = PortfolioValuator.valueAt(inputs, today).holdings().stream()
				.collect(Collectors.groupingBy(holding -> holding.instrument().getId(), LinkedHashMap::new, Collectors.toList()));
		return held.values().stream()
				.map(holdings -> new Stock(holdings.get(0).instrument(), holdings, trades.get(holdings.get(0).instrument().getId())))
				.sorted(Comparator.comparing(Stock::value).reversed())
				.toList();
	}

	private Comparison compare(Inputs inputs, Stock stock, LocalDate from) {
		Instrument instrument = stock.instrument();
		LocalDate priceDate = stock.holdings().get(0).priceDate();
		LocalDate firstTrade = stock.trades().get(0).getTradeDate();
		if (priceDate == null || !priceDate.isAfter(firstTrade)) {
			return new Comparison(null, null, "산 뒤의 시세가 아직 없어 비교할 수 없습니다.");
		}
		IndexHistory index = insightService.indexHistory(instrument, from);
		if (index == null) {
			return new Comparison(null, null, "채권, 원자재, 미국과 한국 외 지역처럼 알맞은 비교 지수가 없는 종목입니다.");
		}
		NavigableMap<LocalDate, BigDecimal> closes = new TreeMap<>();
		inputs.pricesByInstrument().getOrDefault(instrument.getId(), new TreeMap<LocalDate, Price>())
				.forEach((date, price) -> closes.put(date, price.getClosePrice()));
		boolean uncovered = stock.trades().stream().anyMatch(trade -> trade.getType() == TransactionType.OPENING
				&& MarketTwin.closeOn(closes, trade.getTradeDate()) == null);
		if (uncovered) {
			insightService.closes(instrument.getMarket(), instrument.getSymbol(), firstTrade).forEach(closes::putIfAbsent);
		}
		MarketTwin.Result result = MarketTwin.compare(stock.trades(), stock.value(), priceDate, stock.holdings().get(0).fxRate(),
				closes, index.closes(), instrument.isForeignCurrency() ? inputs.fxByCurrency().get(instrument.getTradingCurrency()) : null);
		return new Comparison(index.label(), result, result == null ? "산 날의 시세나 지수 가격을 받지 못해 비교할 수 없습니다." : null);
	}

	private static List<String> page(int number, Stock stock, InstrumentInsightResponse insight, Comparison comparison) {
		Instrument instrument = stock.instrument();
		HoldingValue any = stock.holdings().get(0);
		BigDecimal quantity = stock.sum(holding -> holding.position().quantity());
		BigDecimal average = stock.sum(holding -> holding.position().costLocal())
				.divide(quantity, HoldingsCalculator.SCALE, RoundingMode.HALF_UP);
		String currency = instrument.getTradingCurrency();

		List<String> lines = new ArrayList<>(List.of(
				"# %d. %s (%s)".formatted(number, instrument.getName(), TransactionCsv.instrumentCode(instrument)),
				"## 내 보유",
				"수량: " + text(quantity, "주"),
				"평단: " + price(average, currency),
				"현재가: " + price(any.closePrice(), currency)
						+ (any.priceDate() == null ? " (시세가 없어 평단으로 계산)" : " (" + any.priceDate() + " 시세)"),
				"평가액: " + won(stock.value()),
				"평가손익: " + signedWon(stock.value().subtract(stock.cost())) + " (" + signed(rate(stock.value(), stock.cost()), "%") + ")"));
		if (instrument.isForeignCurrency()) {
			lines.add("평가손익 중 주가: " + signedWon(stock.sum(holding -> holding.valuation().priceEffectKrw()))
					+ ", 환율: " + signedWon(stock.sum(holding -> holding.valuation().fxEffectKrw())));
		}
		lines.add("계좌: " + stock.holdings().stream().map(holding -> holding.account().getName()).collect(Collectors.joining(", ")));

		Valuation valuation = insight.valuation();
		CandleMetrics metrics = insight.metrics();
		lines.add("## 지금 비싼 편인가");
		lines.add("PER (이익 대비 주가): " + (valuation == null ? NONE : text(valuation.per(), "배")));
		lines.add("PBR (순자산 대비 주가): " + (valuation == null ? NONE : text(valuation.pbr(), "배")));
		lines.add("최근 1년 가격: " + (valuation == null || valuation.low52w() == null || valuation.high52w() == null
				? NONE
				: price(valuation.low52w(), currency) + " ~ " + price(valuation.high52w(), currency)));
		lines.add("1년 가격 위치: " + (valuation == null ? NONE : position(valuation.positionIn52wPct())));
		lines.add("최근 20일 평균 대비: " + (metrics == null ? NONE : signed(metrics.ma20DisparityPct(), "%")));
		lines.add("최근 60일 최고가 대비: " + (metrics == null ? NONE : signed(metrics.drawdownFromHigh60dPct(), "%")));

		lines.add("## 시장보다 잘했나");
		if (comparison.result() == null) {
			lines.add(comparison.missing());
		} else {
			lines.add("비교 지수: " + comparison.index() + " ETF");
			lines.add("비교 기간: " + stock.trades().get(0).getTradeDate() + " ~ " + any.priceDate());
			lines.addAll(comparisonLines(comparison.result(), comparison.index()));
		}
		MarketComparison recent = insight.marketComparison();
		if (recent != null) {
			lines.add("최근 주가의 시장 대비: 20일 " + signed(recent.excess20dPct(), "%p") + ", 60일 " + signed(recent.excess60dPct(), "%p"));
		}

		lines.add("## 왜 샀나");
		if (StringUtils.hasText(instrument.getWatchMemo())) {
			lines.add("관심 종목 메모: " + instrument.getWatchMemo());
		}
		for (LedgerTransaction trade : stock.trades()) {
			String action = switch (trade.getType()) {
				case OPENING -> "기초잔고";
				case BUY -> "매수";
				default -> "매도";
			};
			lines.add("%s %s %s x %s, 이유: %s".formatted(trade.getTradeDate(), action, text(trade.getQuantity(), "주"),
					price(trade.getPrice(), currency), StringUtils.hasText(trade.getMemo()) ? trade.getMemo() : "적지 않음"));
		}
		return lines;
	}

	private static List<String> comparisonLines(MarketTwin.Result result, String index) {
		BigDecimal gap = gap(result);
		String verdict = gap.signum() == 0 ? "시장과 같음" : gap.signum() > 0 ? "시장보다 앞섬" : "시장보다 뒤처짐";
		return List.of(
				"넣은 돈: " + won(result.invested()),
				"내 결과: " + won(result.mine()) + " (" + signed(result.minePct(), "%") + ")",
				"같은 돈을 " + index + "에 넣었다면: " + won(result.market()) + " (" + signed(result.marketPct(), "%") + ")",
				"차이: " + signedWon(result.mine().subtract(result.market())) + " (" + signed(gap, "%p") + "), " + verdict);
	}

	private static BigDecimal gap(MarketTwin.Result result) {
		return result.minePct().subtract(result.marketPct());
	}

	private static BigDecimal rate(BigDecimal value, BigDecimal cost) {
		return cost.signum() == 0 ? null : value.subtract(cost).multiply(HUNDRED).divide(cost, 2, RoundingMode.HALF_UP);
	}

	private static String position(BigDecimal position) {
		if (position == null) {
			return NONE;
		}
		String side = position.doubleValue() >= 80 ? "최고가에 가까움" : position.doubleValue() <= 20 ? "최저가에 가까움" : "중간";
		return text(position, "") + " (" + side + ")";
	}

	private static String text(BigDecimal value, String unit) {
		return value == null ? NONE : "%,.8f".formatted(value).replaceFirst("\\.?0+$", "") + unit;
	}

	private static String price(BigDecimal value, String currency) {
		return value == null ? NONE
				: text(value.setScale("KRW".equals(currency) ? 0 : 4, RoundingMode.HALF_UP), "KRW".equals(currency) ? "원" : " " + currency);
	}

	private static String won(BigDecimal value) {
		return price(value, "KRW");
	}

	private static String signed(BigDecimal value, String unit) {
		return value == null ? NONE : "%+,.2f".formatted(PortfolioNumbers.percent(value)) + unit;
	}

	private static String signedWon(BigDecimal value) {
		return "%+,.0f원".formatted(PortfolioNumbers.krw(value));
	}
}
