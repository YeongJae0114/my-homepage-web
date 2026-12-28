package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.MarketComparison;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.Valuation;
import com.myhome.backend.domain.portfolio.entity.Account;
import com.myhome.backend.domain.portfolio.entity.Account.AccountType;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.AssetClass;
import com.myhome.backend.domain.portfolio.entity.Instrument.InstrumentType;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.Instrument.PriceSource;
import com.myhome.backend.domain.portfolio.entity.Instrument.Region;
import com.myhome.backend.domain.portfolio.entity.Instrument.TaxType;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction.TransactionType;
import com.myhome.backend.domain.portfolio.entity.MarketDataSource;
import com.myhome.backend.domain.portfolio.entity.Price;
import com.myhome.backend.domain.portfolio.service.InstrumentInsightService.IndexHistory;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.Inputs;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PortfolioAnalysisServiceTest {

	private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Seoul"));
	private static final LocalDate BOUGHT = TODAY.minusDays(60);

	private final PortfolioDataLoader loader = mock(PortfolioDataLoader.class);
	private final InstrumentInsightService insights = mock(InstrumentInsightService.class);

	@Test
	void answersTheThreeQuestionsForEachHeldStock() throws Exception {
		Instrument stock = instrument(1L, "가상전자", AssetClass.EQUITY);
		Instrument bond = instrument(2L, "가상채권 ETF", AssetClass.BOND);
		String reason = "반도체 회복을 기대해서 샀고, 80,000원이 되면 절반을 팔 계획. ".repeat(4).strip();
		when(loader.load()).thenReturn(new Inputs(List.of(account()), Map.of(1L, stock, 2L, bond), List.of(
				cash(), buy(1L, "10", "50000", "500000", reason), buy(2L, "1", "10000", "10000", null)),
				Map.of(1L, price(1L, "60000"), 2L, price(2L, "9000")), Map.of(), Map.of()));
		InstrumentInsightResponse known = mock(InstrumentInsightResponse.class);
		when(known.valuation()).thenReturn(new Valuation(new BigDecimal("12.30"), new BigDecimal("1.10"),
				new BigDecimal("70000"), new BigDecimal("40000"), new BigDecimal("66.67")));
		when(known.marketComparison()).thenReturn(new MarketComparison("코스피200", new BigDecimal("2.10"), null));
		when(insights.getInsight(anyLong())).thenReturn(mock(InstrumentInsightResponse.class));
		when(insights.getInsight(1L)).thenReturn(known);
		NavigableMap<LocalDate, BigDecimal> index = new TreeMap<>(Map.of(
				BOUGHT, new BigDecimal("100"), TODAY.minusDays(1), new BigDecimal("110")));
		when(insights.indexHistory(eq(stock), any())).thenReturn(new IndexHistory("코스피200", index));

		List<String> lines = new PortfolioAnalysisService(loader, insights).stocks();

		assertThat(lines).contains(
				"1. 가상전자: 수익률 +20.00%, 시장 대비 +10.00%p, 1년 가격 위치 66.67, PER 12.3배",
				"2. 가상채권 ETF: 수익률 -10.00%, 시장 대비 없음, 1년 가격 위치 없음, PER 없음",
				"PER (이익 대비 주가): 12.3배",
				"최근 1년 가격: 40,000원 ~ 70,000원",
				"1년 가격 위치: 66.67 (중간)",
				"같은 돈을 코스피200에 넣었다면: 550,000원 (+10.00%)",
				"차이: +50,000원 (+10.00%p), 시장보다 앞섬",
				"최근 주가의 시장 대비: 20일 +2.10%p, 60일 없음",
				BOUGHT + " 매수 10주 x 50,000원, 이유: " + reason,
				BOUGHT + " 매수 1주 x 10,000원, 이유: 적지 않음");
		assertThat(lines).anySatisfy(line -> assertThat(line).contains("알맞은 비교 지수가 없는"));

		byte[] pdf = ExportPdf.writeDocument("내 종목 분석", lines);
		Files.write(Path.of("build", "export-analysis.pdf"), pdf); // to look at after a run
		PdfReader reader = new PdfReader(pdf);
		assertThat(reader.getNumberOfPages()).isEqualTo(3);
		String page = new PdfTextExtractor(reader).getTextFromPage(2).replaceAll("\\s+", "");
		assertThat(page).contains("차이:+50,000원(+10.00%p),시장보다앞섬", reason.replaceAll("\\s+", ""));
		reader.close();
	}

	@Test
	void anEmptyPortfolioStillGivesAFile() {
		when(loader.load()).thenReturn(new Inputs(List.of(), Map.of(), List.of(), Map.of(), Map.of(), Map.of()));
		assertThat(new PortfolioAnalysisService(loader, insights).stocks()).contains("보유한 종목이 없습니다.");
	}

	private static Account account() {
		return withId(1L, Account.builder().name("증권").institution("시험").accountType(AccountType.BROKERAGE).build());
	}

	private static Instrument instrument(long id, String name, AssetClass assetClass) {
		return withId(id, Instrument.builder().symbol("00000" + id).name(name).market(Market.KRX).tradingCurrency("KRW")
				.instrumentType(InstrumentType.STOCK).underlyingAssetClass(assetClass).exposureRegion(Region.KR)
				.taxType(TaxType.DOMESTIC_STOCK).priceSource(PriceSource.KIS).active(true).build());
	}

	private static LedgerTransaction cash() {
		return LedgerTransaction.builder().id(1L).accountId(1L).type(TransactionType.OPENING).tradeDate(BOUGHT)
				.amount(new BigDecimal("1000000")).build();
	}

	private static LedgerTransaction buy(long instrument, String quantity, String price, String amount, String memo) {
		return LedgerTransaction.builder().id(1 + instrument).accountId(1L).instrumentId(instrument).type(TransactionType.BUY)
				.tradeDate(BOUGHT).quantity(new BigDecimal(quantity)).price(new BigDecimal(price))
				.amount(new BigDecimal(amount)).memo(memo).build();
	}

	private static NavigableMap<LocalDate, Price> price(long instrument, String close) {
		LocalDate date = TODAY.minusDays(1);
		Price price = new Price(instrument, date);
		price.record(new BigDecimal(close), MarketDataSource.KIS, true, date.atStartOfDay());
		return new TreeMap<>(Map.of(date, price));
	}

	private static <T> T withId(long id, T entity) {
		ReflectionTestUtils.setField(entity, "id", id);
		return entity;
	}
}
