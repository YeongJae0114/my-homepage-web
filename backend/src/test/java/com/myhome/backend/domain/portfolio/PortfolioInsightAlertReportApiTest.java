package com.myhome.backend.domain.portfolio;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.myhome.backend.domain.portfolio.entity.AiReport;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportDataSource;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportStatus;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import com.myhome.backend.domain.portfolio.repository.AiReportRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url="
		+ "jdbc:h2:mem:portfolio_insight_alert_report_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@WithMockUser(roles = "OWNER")
class PortfolioInsightAlertReportApiTest {

	private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Seoul"));

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private AiReportRepository aiReportRepository;

	@Test
	void insightFallsBackToStoredPricesAndAlertsAndReportsValidateCleanly() throws Exception {
		long isa = create("/api/portfolio/accounts", """
				{"name":"IBK ISA","institution":"IBK투자증권","accountType":"ISA","accountNumberLast4":"7766",
				 "isaBenefitType":"LOW_INCOME","openedAt":"%s"}""".formatted(TODAY.minusYears(1)));
		long hyundai = create("/api/portfolio/instruments", """
				{"symbol":"005380","name":"현대차","market":"KRX","instrumentType":"STOCK",
				 "underlyingAssetClass":"EQUITY","exposureRegion":"KR","fxHedged":false,"taxType":"DOMESTIC_STOCK"}""");

		send(post("/api/portfolio/transactions"), """
				{"accountId":%d,"type":"OPENING","tradeDate":"%s","instrumentId":%d,
				 "quantity":5,"price":563800,"amount":2819000,"useLatestPrice":false}"""
				.formatted(isa, TODAY.minusDays(10), hyundai))
				.andExpect(status().isCreated());

		send(put("/api/portfolio/prices"), """
				{"date":"%s","items":[{"instrumentId":%d,"closePrice":270000}]}"""
				.formatted(TODAY.minusDays(2), hyundai))
				.andExpect(status().isNoContent());
		send(put("/api/portfolio/prices"), """
				{"date":"%s","items":[{"instrumentId":%d,"closePrice":264500}]}"""
				.formatted(TODAY.minusDays(1), hyundai))
				.andExpect(status().isNoContent());

		// 1. Insight endpoint falls back to STORED_PRICES with avgBuyPriceLocal & returnFromAvgPct when Toss is unconfigured
		mockMvc.perform(get("/api/portfolio/instruments/%d/insight".formatted(hyundai)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.symbol").value("005380"))
				.andExpect(jsonPath("$.source").value("STORED_PRICES"))
				.andExpect(jsonPath("$.holdingQuantity").value(5))
				.andExpect(jsonPath("$.avgBuyPriceLocal").value(563800))
				.andExpect(jsonPath("$.returnFromAvgPct").value(-53.09))
				.andExpect(jsonPath("$.candles.length()").value(2))
				.andExpect(jsonPath("$.metrics.latestClose").value(264500));

		// Buying more at another price blends the average; each trade keeps its own price, newest first
		send(post("/api/portfolio/transactions"), """
				{"accountId":%d,"type":"OPENING","tradeDate":"%s","amount":2000000}"""
				.formatted(isa, TODAY.minusDays(9)))
				.andExpect(status().isCreated());
		send(post("/api/portfolio/transactions"), """
				{"accountId":%d,"type":"BUY","tradeDate":"%s","instrumentId":%d,
				 "quantity":5,"price":263800,"amount":1319000}"""
				.formatted(isa, TODAY.minusDays(1), hyundai))
				.andExpect(status().isCreated());
		mockMvc.perform(get("/api/portfolio/instruments/%d/insight".formatted(hyundai)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.avgBuyPriceLocal").value(413800))
				.andExpect(jsonPath("$.facts[0].label").value("현재가"))
				.andExpect(jsonPath("$.trades.length()").value(2))
				.andExpect(jsonPath("$.trades[0].type").value("BUY"))
				.andExpect(jsonPath("$.trades[0].price").value(263800))
				.andExpect(jsonPath("$.trades[0].quantityAfter").value(10))
				.andExpect(jsonPath("$.trades[0].avgPriceAfter").value(413800))
				.andExpect(jsonPath("$.trades[1].type").value("OPENING"))
				.andExpect(jsonPath("$.trades[1].avgPriceAfter").value(563800));

		// 2. Alert rule CRUD & validation
		send(post("/api/portfolio/alerts"), """
				{"ruleType":"PRICE_BELOW","thresholdValue":250000}""")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail", containsString("종목")));

		long ruleId = create("/api/portfolio/alerts", """
				{"instrumentId":%d,"ruleType":"PRICE_BELOW","thresholdValue":250000,"oneShot":true,"cooldownMinutes":240,"memo":"1차 매수"}"""
				.formatted(hyundai));

		mockMvc.perform(get("/api/portfolio/alerts"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].id").value(ruleId))
				.andExpect(jsonPath("$[0].instrumentSymbol").value("005380"))
				.andExpect(jsonPath("$[0].enabled").value(true));

		send(put("/api/portfolio/alerts/" + ruleId), """
				{"instrumentId":%d,"ruleType":"PRICE_BELOW","thresholdValue":245000,"oneShot":false,"cooldownMinutes":120,"enabled":false}"""
				.formatted(hyundai))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.enabled").value(false))
				.andExpect(jsonPath("$.thresholdValue").value(245000));

		mockMvc.perform(delete("/api/portfolio/alerts/" + ruleId).with(csrf()))
				.andExpect(status().isNoContent());

		// 3. Unconfigured Discord / Gemini return clear 400 ProblemDetail, and /integrations exposes all 5 sources
		mockMvc.perform(post("/api/portfolio/notifications/test").with(csrf()))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail", containsString("DISCORD_WEBHOOK_URL")));

		mockMvc.perform(post("/api/portfolio/reports/generate").with(csrf()))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail", containsString("GEMINI_API_KEY")));

		mockMvc.perform(get("/api/portfolio/reports"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(0));

		mockMvc.perform(post("/api/portfolio/prices/backfill?days=30").with(csrf()))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail", containsString("KIS")));

		// 4. Paginated AI report archive with category & date filtering
		AiReport usOld = readyReport(TODAY.minusDays(10), ReportType.MORNING_BRIEF, "미국 증시 강세", Instant.now().minusSeconds(300));
		AiReport krMid = readyReport(TODAY.minusDays(3), ReportType.DAILY_BRIEF, "코스피 반등", Instant.now().minusSeconds(200));
		AiReport usRecent = readyReport(TODAY, ReportType.MORNING_BRIEF, "연준 동결 시사", Instant.now().minusSeconds(100));
		aiReportRepository.save(usOld);
		aiReportRepository.save(krMid);
		aiReportRepository.save(usRecent);

		mockMvc.perform(get("/api/portfolio/reports/page?category=ALL&page=0&size=2"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items.length()").value(2))
				.andExpect(jsonPath("$.totalElements").value(3))
				.andExpect(jsonPath("$.hasNext").value(true))
				.andExpect(jsonPath("$.categoryCounts.ALL").value(3))
				.andExpect(jsonPath("$.categoryCounts.US").value(2))
				.andExpect(jsonPath("$.categoryCounts.KR").value(1));

		mockMvc.perform(get("/api/portfolio/reports/page?category=US&fromDate=%s&toDate=%s"
						.formatted(TODAY.minusDays(5), TODAY)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items.length()").value(1))
				.andExpect(jsonPath("$.items[0].headline").value("연준 동결 시사"))
				.andExpect(jsonPath("$.categoryCounts.ALL").value(2))
				.andExpect(jsonPath("$.categoryCounts.US").value(1))
				.andExpect(jsonPath("$.categoryCounts.KR").value(1));

		mockMvc.perform(get("/api/portfolio/instruments/%d/insight?range=1Y".formatted(hyundai)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.range").value("1Y"))
				.andExpect(jsonPath("$.periodHigh").value(270000))
				.andExpect(jsonPath("$.periodLow").value(264500));

		// Historical attribution endpoint + dividend cashflow & ISA endpoint
		send(post("/api/portfolio/transactions"), """
				{"accountId":%d,"type":"DIVIDEND","tradeDate":"%s","instrumentId":%d,"amount":100000,"tax":0}"""
				.formatted(isa, TODAY.minusDays(1), hyundai))
				.andExpect(status().isCreated());

		mockMvc.perform(get("/api/portfolio/dashboard/attribution?period=1M&asOf=%s".formatted(TODAY)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.period").value("1M"))
				.andExpect(jsonPath("$.currentPeriod").value(true))
				.andExpect(jsonPath("$.periodLabel").isNotEmpty());

		mockMvc.perform(get("/api/portfolio/cashflow?year=%d".formatted(TODAY.getYear())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.summary.yearTotalNetKrw").value(100000))
				.andExpect(jsonPath("$.isa.benefitType").value("LOW_INCOME"))
				.andExpect(jsonPath("$.isa.taxFreeLimitKrw").value(4000000))
				.andExpect(jsonPath("$.isa.estimatedTaxSavedKrw").value(15400));

		mockMvc.perform(get("/api/portfolio/reports/page?fromDate=%s&toDate=%s"
						.formatted(TODAY, TODAY.minusDays(2))))
				.andExpect(status().isBadRequest());

		// 5. Watchlist quick-add, patch toggle, and Market Radar endpoint
		String addedWatch = send(post("/api/portfolio/watchlist/quick-add"), """
				{"symbol":"NVDA","name":"엔비디아","market":"NASDAQ","instrumentType":"STOCK","watchMemo":"120달러 이하 분할매수"}""")
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.symbol").value("NVDA"))
				.andExpect(jsonPath("$.watchMemo").value("120달러 이하 분할매수"))
				.andReturn().getResponse().getContentAsString();
		long nvdaId = ((Number) JsonPath.read(addedWatch, "$.instrumentId")).longValue();

		mockMvc.perform(get("/api/portfolio/watchlist"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].symbol").value("NVDA"));

		mockMvc.perform(get("/api/portfolio/market-radar"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.kisConfigured").value(false))
				.andExpect(jsonPath("$.watchlist.length()").value(1));

		send(patch("/api/portfolio/instruments/%d/watch".formatted(nvdaId)), """
				{"watched":false,"watchMemo":null}""")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.watched").value(false));

		mockMvc.perform(get("/api/portfolio/watchlist"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(0));

		send(post("/api/portfolio/watchlist/quick-add"), """
				{"symbol":"001234","name":"가상 미국주식 ETF","market":"KRX","instrumentType":"ETF",
				 "exposureRegion":"US","underlyingAssetClass":"EQUITY","taxType":"OTHER_ETF","fxHedged":false}""")
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.tradingCurrency").value("KRW"));
		mockMvc.perform(get("/api/portfolio/instruments"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[?(@.symbol == '001234' && @.exposureRegion == 'US' && @.taxType == 'OTHER_ETF')]").isNotEmpty());

		mockMvc.perform(get("/api/portfolio/integrations"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.kis.configured").value(false))
				.andExpect(jsonPath("$.kexim.configured").value(false))
				.andExpect(jsonPath("$.toss.configured").value(false))
				.andExpect(jsonPath("$.gemini.configured").value(false))
				.andExpect(jsonPath("$.discord.configured").value(false));
	}

	private static AiReport readyReport(LocalDate date, ReportType type, String headline, Instant createdAt) {
		AiReport report = AiReport.builder()
				.reportDate(date)
				.reportType(type)
				.status(ReportStatus.GENERATING)
				.modelName("gemini-flash-latest")
				.marketDataSource(ReportDataSource.KIS_ONLY)
				.createdAt(createdAt)
				.build();
		report.complete("gemini-flash-latest", ReportDataSource.KIS_ONLY, headline, "{}", "{}", createdAt.plusSeconds(10));
		return report;
	}

	private long create(String path, String body) throws Exception {
		String response = send(post(path), body).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		return ((Number) JsonPath.read(response, "$.id")).longValue();
	}

	private ResultActions send(MockHttpServletRequestBuilder request, String body) throws Exception {
		return mockMvc.perform(request.with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
	}
}
