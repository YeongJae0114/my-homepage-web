package com.myhome.backend.domain.portfolio;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url="
		+ "jdbc:h2:mem:portfolio_holdings_import_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@WithMockUser(roles = "OWNER")
class HoldingsImportApiTest {

	private static final String IMPORT = "/api/portfolio/holdings-import";
	private static final String JPEG = Base64.getEncoder().encodeToString(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0});
	private static final String TODAY = LocalDate.now(ZoneId.of("Asia/Seoul")).toString();

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private GeminiReportClient geminiClient;

	@Test
	void readsRowsWithoutTrustingTheModelsNumberFormat() throws Exception {
		when(geminiClient.isConfigured()).thenReturn(true);
		when(geminiClient.readHoldingsImage(JPEG)).thenReturn("""
				{"holdings":[
				  {"name":"가상 ETF","code":null,"quantity":"1,200주","avgPrice":null,"purchaseAmount":"12,000,000원","currentPrice":10500,"currency":"KRW"},
				  {"name":"흐린 종목","quantity":null,"avgPrice":-5,"currency":"USD"},
				  {"name":null,"quantity":3}
				],"cash":"50,000"}""");

		postJson(IMPORT + "/parse", "{\"jpegBase64\":\"" + JPEG + "\"}").andExpect(status().isOk())
				.andExpect(jsonPath("$.rows", hasSize(2)))
				.andExpect(jsonPath("$.rows[0].quantity").value(1200))
				.andExpect(jsonPath("$.rows[0].avgPrice").value(10000))
				.andExpect(jsonPath("$.rows[1].avgPrice").isEmpty())
				.andExpect(jsonPath("$.rows[1].currency").value("USD"))
				.andExpect(jsonPath("$.cash").value(50000));
	}

	@Test
	void rejectsBadImagesAndReportsReadFailuresWithoutDetails() throws Exception {
		when(geminiClient.isConfigured()).thenReturn(true);
		postJson(IMPORT + "/parse", "{\"jpegBase64\":\"aGVsbG8=\"}").andExpect(status().isBadRequest());
		postJson(IMPORT + "/parse", "{\"jpegBase64\":\"" + "A".repeat(1_000_001) + "\"}").andExpect(status().isBadRequest());
		verify(geminiClient, never()).readHoldingsImage(anyString());

		when(geminiClient.readHoldingsImage(JPEG)).thenReturn("not json 가상 ETF");
		postJson(IMPORT + "/parse", "{\"jpegBase64\":\"" + JPEG + "\"}").andExpect(status().isBadGateway())
				.andExpect(jsonPath("$.detail").value("캡처를 읽지 못했습니다. 잠시 후 다시 시도하세요"));

		when(geminiClient.isConfigured()).thenReturn(false);
		postJson(IMPORT + "/parse", "{\"jpegBase64\":\"" + JPEG + "\"}").andExpect(status().isServiceUnavailable());
	}

	@Test
	void requiresOwnerAndCsrf() throws Exception {
		mockMvc.perform(post(IMPORT + "/preview").with(anonymous()).with(csrf())
				.contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
		mockMvc.perform(post(IMPORT + "/apply")
				.contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
	}

	@Test
	void firstImportOpensTheAccountThenLaterImportsRecordOnlyDifferences() throws Exception {
		long account = account("ISA");
		long kept = instrument("111110");
		long sold = instrument("111120");

		String first = preview(account, row(kept, "10", "10000", "10500") + "," + row(sold, "3", "20000", "21000"), true)
				.andExpect(jsonPath("$.firstImport").value(true))
				.andExpect(jsonPath("$.lines[0].type").value("OPENING"))
				.andReturn().getResponse().getContentAsString();
		String opening = apply(account, first, entry(account, "OPENING", kept, "10", "10000") + ","
				+ entry(account, "OPENING", sold, "3", "20000") + ","
				+ "{\"accountId\":%d,\"type\":\"OPENING\",\"tradeDate\":\"%s\",\"amount\":500000}".formatted(account, TODAY));
		postJson(IMPORT + "/apply", opening).andExpect(status().isCreated()).andExpect(jsonPath("$.saved").value(3));
		// Tapping save twice must not double the holdings.
		postJson(IMPORT + "/apply", opening).andExpect(status().isConflict());
		assertEntries(account, 3);

		String second = preview(account, row(kept, "15", "11000", "12500"), true)
				.andExpect(jsonPath("$.firstImport").value(false))
				.andExpect(jsonPath("$.ledgerCash").value(500000))
				.andExpect(jsonPath("$.lines", hasSize(2)))
				.andExpect(jsonPath("$.lines[0].change").value("INCREASED"))
				.andExpect(jsonPath("$.lines[0].quantity").value(5))
				.andExpect(jsonPath("$.lines[0].price").value(13000))
				.andExpect(jsonPath("$.lines[1].change").value("MISSING"))
				.andExpect(jsonPath("$.lines[1].type").value("SELL"))
				.andReturn().getResponse().getContentAsString();
		postJson(IMPORT + "/apply", apply(account, second, entry(account, "BUY", kept, "5", "13000")))
				.andExpect(status().isCreated());

		preview(account, row(kept, "15", "11000", null), false)
				.andExpect(jsonPath("$.lines", hasSize(1)))
				.andExpect(jsonPath("$.lines[0].change").value("SAME"))
				.andExpect(jsonPath("$.lines[0].note").isEmpty())
				.andExpect(jsonPath("$.ledgerCash").value(435000));
	}

	@Test
	void savesNothingWhenOneEntryIsInvalid() throws Exception {
		long account = account("BROKERAGE");
		long other = account("BROKERAGE");
		long instrument = instrument("111130");
		String preview = preview(account, row(instrument, "1", "1000", null), false).andReturn().getResponse().getContentAsString();

		postJson(IMPORT + "/apply", apply(account, preview, entry(account, "BUY", instrument, "1", "1000") + ","
				+ entry(account, "SELL", instrument, "9", "1000"))).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail", containsString("매도 수량이 보유 수량을 초과")));
		postJson(IMPORT + "/apply", apply(account, preview, entry(other, "BUY", instrument, "1", "1000")))
				.andExpect(status().isBadRequest());
		assertEntries(account, 0);

		postPreview(account, row(instrument, "1", "1000", null) + "," + row(instrument, "2", "1000", null), false)
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail", containsString("두 번")));
		postPreview(account("BANK"), "", false).andExpect(status().isBadRequest());
	}

	private ResultActions preview(long account, String rows, boolean complete) throws Exception {
		return postPreview(account, rows, complete).andExpect(status().isOk());
	}

	private ResultActions postPreview(long account, String rows, boolean complete) throws Exception {
		return postJson(IMPORT + "/preview", "{\"accountId\":%d,\"rows\":[%s],\"complete\":%s}".formatted(account, rows, complete));
	}

	private static String row(long instrument, String quantity, String average, String current) {
		return "{\"instrumentId\":%d,\"quantity\":%s,\"avgPrice\":%s,\"currentPrice\":%s}"
				.formatted(instrument, quantity, average, current);
	}

	private static String entry(long account, String type, long instrument, String quantity, String price) {
		return "{\"accountId\":%d,\"type\":\"%s\",\"tradeDate\":\"%s\",\"instrumentId\":%d,\"quantity\":%s,\"price\":%s}"
				.formatted(account, type, TODAY, instrument, quantity, price);
	}

	private static String apply(long account, String preview, String entries) {
		return "{\"accountId\":%d,\"ledgerVersion\":\"%s\",\"transactions\":[%s]}"
				.formatted(account, JsonPath.<String>read(preview, "$.ledgerVersion"), entries);
	}

	private void assertEntries(long account, int count) throws Exception {
		mockMvc.perform(get("/api/portfolio/transactions").param("accountId", "" + account))
				.andExpect(jsonPath("$.totalElements").value(count));
	}

	private long account(String type) throws Exception {
		return id(postJson("/api/portfolio/accounts",
				"{\"name\":\"가상 %s\",\"institution\":\"테스트\",\"accountType\":\"%s\"}".formatted(type, type)));
	}

	private long instrument(String symbol) throws Exception {
		return id(postJson("/api/portfolio/instruments", """
				{"symbol":"%s","name":"가상 %s","market":"KRX","instrumentType":"ETF","underlyingAssetClass":"EQUITY",
				 "exposureRegion":"KR","fxHedged":false,"taxType":"DOMESTIC_EQUITY_ETF"}""".formatted(symbol, symbol)));
	}

	private static long id(ResultActions created) throws Exception {
		return JsonPath.<Integer>read(created.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
	}

	private ResultActions postJson(String path, String body) throws Exception {
		return mockMvc.perform(post(path).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
	}
}
