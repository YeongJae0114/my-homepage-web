package com.myhome.backend.domain.portfolio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.myhome.backend.domain.portfolio.service.MarketDataService;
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

/** Won and dollars side by side: 1 USD is 1,400 won on the first day and 1,450 from yesterday. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url="
		+ "jdbc:h2:mem:portfolio_dollar_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@WithMockUser(roles = "OWNER")
class DollarCashApiTest {

	private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Seoul"));
	private static final LocalDate FIRST = TODAY.minusDays(10);
	private static final LocalDate YESTERDAY = TODAY.minusDays(1);
	private static final String TRADES = "/api/portfolio/transactions";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private MarketDataService marketDataService;

	@Test
	void keepsDollarsAsDollarsFromSaleToPurchase() throws Exception {
		long account = create("/api/portfolio/accounts", """
				{"name":"해외 계좌","institution":"테스트","accountType":"BROKERAGE"}""");
		long sold = create("/api/portfolio/instruments", stock("AAPL", "NASDAQ", "US", "FOREIGN_STOCK"));
		long bought = create("/api/portfolio/instruments", stock("NVDA", "NASDAQ", "US", "FOREIGN_STOCK"));
		long korean = create("/api/portfolio/instruments", stock("005930", "KRX", "KR", "DOMESTIC_STOCK"));
		rate(FIRST, 1400);
		rate(YESTERDAY, 1450);
		send(put("/api/portfolio/prices"), """
				{"date":"%s","items":[{"instrumentId":%d,"closePrice":100},{"instrumentId":%d,"closePrice":100}]}"""
				.formatted(FIRST, sold, bought)).andExpect(status().isNoContent());
		create(TRADES, trade(account, sold, "OPENING", FIRST, 10, ",\"fxRate\":1400"));

		// Sold for dollars: the rate of that day is filled in and no won moves.
		send(post(TRADES), trade(account, sold, "SELL", FIRST, 10, ",\"currency\":\"USD\""))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.amountUsd").value(1000))
				.andExpect(jsonPath("$.fxRate").value(1400))
				.andExpect(jsonPath("$.amount").value(1400000));
		assertThat(marketDataService.heldForeignCurrencies()).contains("USD");
		dashboard()
				.andExpect(jsonPath("$.summary.netWorth").value(1450000))
				.andExpect(jsonPath("$.cash[0].krw").value(0))
				.andExpect(jsonPath("$.cash[0].usd").value(1000))
				.andExpect(jsonPath("$.cash[0].usdKrw").value(1450000))
				.andExpect(jsonPath("$.attribution.cashFxGain").value(50000))
				.andExpect(jsonPath("$.attribution.marketGain").value(50000));

		// The same dollars buy another stock at the new rate: nothing is lost and no cash is left.
		create(TRADES, trade(account, bought, "BUY", YESTERDAY, 10, ",\"currency\":\"USD\""));
		dashboard()
				.andExpect(jsonPath("$.summary.netWorth").value(1450000))
				.andExpect(jsonPath("$.cash").isEmpty())
				.andExpect(jsonPath("$.holdings[0].costKrw").value(1450000))
				.andExpect(jsonPath("$.attribution.cashFxGain").value(50000));

		// An exchange is not new money; paying 10 won over the base rate shows as a loss.
		send(post(TRADES), """
				{"accountId":%d,"type":"DEPOSIT","tradeDate":"%s","amount":3000000}""".formatted(account, YESTERDAY))
				.andExpect(status().isCreated());
		String exchange = send(post("/api/portfolio/exchanges"), """
				{"accountId":%d,"tradeDate":"%s","toUsd":true,"amountUsd":1000,"amountKrw":1460000}"""
				.formatted(account, YESTERDAY)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		dashboard()
				.andExpect(jsonPath("$.summary.netWorth").value(4440000))
				.andExpect(jsonPath("$.performance.netContribution").value(4400000))
				.andExpect(jsonPath("$.attribution.netContribution").value(3000000))
				.andExpect(jsonPath("$.attribution.cashFxGain").value(40000))
				.andExpect(jsonPath("$.cash[0].krw").value(1540000))
				.andExpect(jsonPath("$.cash[0].usd").value(1000));

		// Fees and tax are typed in dollars. Back to won without an amount uses the base rate.
		send(post(TRADES), trade(account, bought, "SELL", TODAY, 1, ",\"currency\":\"USD\",\"fee\":0.25,\"tax\":0.03"))
				.andExpect(jsonPath("$.amountUsd").value(99.72))
				.andExpect(jsonPath("$.amount").value(144594))
				.andExpect(jsonPath("$.fee").value(363));
		send(post("/api/portfolio/exchanges"), """
				{"accountId":%d,"tradeDate":"%s","toUsd":false,"amountUsd":99.72}""".formatted(account, TODAY))
				.andExpect(status().isCreated());
		// Ordered in won: the broker exchanges, so won cash pays and dollars stay.
		send(post(TRADES), trade(account, bought, "BUY", TODAY, 1, ""))
				.andExpect(jsonPath("$.amountUsd").isEmpty())
				.andExpect(jsonPath("$.amount").value(145000));
		mockMvc.perform(get("/api/portfolio/holdings"))
				.andExpect(jsonPath("$.usdRate").value(1450))
				.andExpect(jsonPath("$.balances[0].cashKrw").value(1539594))
				.andExpect(jsonPath("$.balances[0].cashUsd").value(1000));

		// Dollars move to another account as dollars: nothing is gained, lost or put in.
		long other = create("/api/portfolio/accounts", """
				{"name":"다른 해외 계좌","institution":"테스트","accountType":"BROKERAGE"}""");
		String before = dashboard().andReturn().getResponse().getContentAsString();
		send(post("/api/portfolio/transfers"), """
				{"fromAccountId":%d,"toAccountId":%d,"tradeDate":"%s","amount":300.5,"currency":"USD"}"""
				.formatted(account, other, TODAY))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$[1].amountUsd").value(300.5))
				.andExpect(jsonPath("$[1].amount").value(435725));
		dashboard()
				.andExpect(jsonPath("$.summary.netWorth").value((Object) JsonPath.read(before, "$.summary.netWorth")))
				.andExpect(jsonPath("$.performance.netContribution").value((Object) JsonPath.read(before, "$.performance.netContribution")))
				.andExpect(jsonPath("$.cash[0].usd").value(699.5))
				.andExpect(jsonPath("$.cash[1].usd").value(300.5))
				.andExpect(jsonPath("$.cash[1].krw").value(0));

		// Every kind of entry survives a CSV round trip.
		String csv = JsonPath.read(mockMvc.perform(get(TRADES + "/csv/export")).andReturn().getResponse()
				.getContentAsString(java.nio.charset.StandardCharsets.UTF_8), "$.content");
		assertThat(csv).contains("환전(원→달러)", "환전(달러→원)");
		send(post(TRADES + "/csv/preview"), "{\"content\":%s}".formatted(json(csv)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.newRows").value(0))
				.andExpect(jsonPath("$.duplicateRows").value(9));

		mockMvc.perform(delete(TRADES + "/" + JsonPath.read(exchange, "$[0].id")).with(csrf()))
				.andExpect(status().isNoContent());
		mockMvc.perform(get("/api/portfolio/holdings"))
				.andExpect(jsonPath("$.balances[0].cashKrw").value(2999594))
				.andExpect(jsonPath("$.balances[0].cashUsd").value(-300.5));

		send(post(TRADES), trade(account, korean, "BUY", TODAY, 1, ",\"currency\":\"USD\"")).andExpect(status().isBadRequest());
		// No published rate near the day: ask instead of guessing.
		send(post(TRADES), trade(account, bought, "BUY", FIRST.minusDays(1), 1, ",\"currency\":\"USD\""))
				.andExpect(status().isBadRequest());
	}

	private ResultActions dashboard() throws Exception {
		return mockMvc.perform(get("/api/portfolio/dashboard").param("period", "1Y")).andExpect(status().isOk());
	}

	private void rate(LocalDate date, int won) throws Exception {
		send(put("/api/portfolio/fx-rates"), """
				{"date":"%s","items":[{"currency":"USD","rateToKrw":%d}]}""".formatted(date, won))
				.andExpect(status().isNoContent());
	}

	private long create(String path, String body) throws Exception {
		String response = send(post(path), body).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		return ((Number) JsonPath.read(response, "$.id")).longValue();
	}

	private ResultActions send(MockHttpServletRequestBuilder request, String body) throws Exception {
		return mockMvc.perform(request.with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private static String json(String text) {
		return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "\\r").replace("\n", "\\n") + "\"";
	}

	private static String stock(String symbol, String market, String region, String tax) {
		return """
				{"symbol":"%s","name":"%s","market":"%s","instrumentType":"STOCK","underlyingAssetClass":"EQUITY",
				 "exposureRegion":"%s","fxHedged":false,"taxType":"%s"}""".formatted(symbol, symbol, market, region, tax);
	}

	private static String trade(long account, long instrument, String type, LocalDate date, int quantity, String more) {
		return """
				{"accountId":%d,"type":"%s","tradeDate":"%s","instrumentId":%d,"quantity":%d,"price":100%s}"""
				.formatted(account, type, date, instrument, quantity, more);
	}
}
