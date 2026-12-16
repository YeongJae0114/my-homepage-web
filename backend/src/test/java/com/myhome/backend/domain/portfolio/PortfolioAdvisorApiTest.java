package com.myhome.backend.domain.portfolio;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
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
		+ "jdbc:h2:mem:portfolio_advisor_api_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@WithMockUser(roles = "OWNER")
class PortfolioAdvisorApiTest {

	private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Seoul"));

	@Autowired
	private MockMvc mockMvc;

	@Test
	void advisorProfileCalculatesDcRiskRatioAndEndpointsValidateCleanly() throws Exception {
		long dc = create("/api/portfolio/accounts", """
				{"name":"미래에셋 퇴직연금 DC","institution":"미래에셋증권","accountType":"IRP","accountNumberLast4":"9212"}""");
		long sp500 = create("/api/portfolio/instruments", """
				{"symbol":"360750","name":"TIGER 미국S&P500","market":"KRX","instrumentType":"ETF",
				 "underlyingAssetClass":"EQUITY","exposureRegion":"US","fxHedged":false,"taxType":"OTHER_ETF"}""");
		long ktb3y = create("/api/portfolio/instruments", """
				{"symbol":"114460","name":"ACE 국고채3년","market":"KRX","instrumentType":"ETF",
				 "underlyingAssetClass":"BOND","exposureRegion":"KR","fxHedged":false,"taxType":"OTHER_ETF"}""");

		// 700,000 KRW equity + 300,000 KRW bond -> 70.00% risk asset (triggers >= 68% DC limit warning)
		send(post("/api/portfolio/transactions"), """
				{"accountId":%d,"type":"OPENING","tradeDate":"%s","instrumentId":%d,
				 "quantity":70,"price":10000,"amount":700000,"useLatestPrice":false}"""
				.formatted(dc, TODAY.minusDays(5), sp500))
				.andExpect(status().isCreated());
		send(post("/api/portfolio/transactions"), """
				{"accountId":%d,"type":"OPENING","tradeDate":"%s","instrumentId":%d,
				 "quantity":3,"price":100000,"amount":300000,"useLatestPrice":false}"""
				.formatted(dc, TODAY.minusDays(5), ktb3y))
				.andExpect(status().isCreated());

		send(put("/api/portfolio/prices"), """
				{"date":"%s","items":[{"instrumentId":%d,"closePrice":10000},{"instrumentId":%d,"closePrice":100000}]}"""
				.formatted(TODAY.minusDays(1), sp500, ktb3y))
				.andExpect(status().isNoContent());

		// 1. Default profile + live DC 70% risk ratio context
		mockMvc.perform(get("/api/portfolio/advisor/profile"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.horizon").value("LONG"))
				.andExpect(jsonPath("$.riskTolerance").value("BALANCED"))
				.andExpect(jsonPath("$.contextSummary.dcTotalKrw").value(1000000))
				.andExpect(jsonPath("$.contextSummary.dcRiskAssetPct").value(70.0))
				.andExpect(jsonPath("$.contextSummary.dcSafeAssetPct").value(30.0))
				.andExpect(jsonPath("$.contextSummary.dcRiskLimitWarning").value(true))
				.andExpect(jsonPath("$.contextSummary.usExposurePct").value(70.0))
				.andExpect(jsonPath("$.contextSummary.topHoldingName").value("TIGER 미국S&P500"));

		// 2. Update investor profile and verify persistence
		send(put("/api/portfolio/advisor/profile"), """
				{"monthlyContributionKrw":1500000,"horizon":"LONG","riskTolerance":"AGGRESSIVE",
				 "investmentGoal":"ISA 3년 만기 극대화 및 퇴직연금 안정적 복리"}""")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.monthlyContributionKrw").value(1500000))
				.andExpect(jsonPath("$.riskTolerance").value("AGGRESSIVE"))
				.andExpect(jsonPath("$.investmentGoal").value("ISA 3년 만기 극대화 및 퇴직연금 안정적 복리"));

		// 3. Threads list starts empty; ask & morning brief return clear 400 when Gemini is unconfigured
		mockMvc.perform(get("/api/portfolio/advisor/threads"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(0));

		send(post("/api/portfolio/advisor/ask"), """
				{"question":"   "}""")
				.andExpect(status().isBadRequest());

		send(post("/api/portfolio/advisor/ask"), """
				{"question":"이번 달 150만원 어디에 투자할까요?"}""")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail", containsString("GEMINI_API_KEY")));

		mockMvc.perform(post("/api/portfolio/reports/generate?type=MORNING_BRIEF").with(csrf()))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail", containsString("GEMINI_API_KEY")));
	}

	private long create(String path, String body) throws Exception {
		String response = send(post(path), body).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		return ((Number) JsonPath.read(response, "$.id")).longValue();
	}

	private ResultActions send(MockHttpServletRequestBuilder request, String body) throws Exception {
		return mockMvc.perform(request.with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
	}
}
