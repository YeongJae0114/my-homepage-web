package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import com.myhome.backend.domain.portfolio.repository.LedgerTransactionRepository;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
import org.springframework.web.server.ResponseStatusException;

/** Reads the finished PDF back as text and compares it with what is stored. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url="
		+ "jdbc:h2:mem:portfolio_export_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@WithMockUser(roles = "OWNER")
class PortfolioExportTest {

	private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Seoul"));
	private static final LocalDate START = TODAY.minusDays(200);

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private LedgerTransactionRepository transactions;

	@Test
	void pdfHoldsTheStoredValuesExactly() throws Exception {
		long brokerage = create("/api/portfolio/accounts", account("내 증권 계좌", "BROKERAGE"));
		long bank = create("/api/portfolio/accounts", account("생활비 통장", "BANK"));
		long loan = create("/api/portfolio/accounts", account("전세 대출", "LOAN"));
		long etf = create("/api/portfolio/instruments", """
				{"symbol":"360750","name":"TIGER 미국S&P500 (긴 이름) 뷁","market":"KRX","instrumentType":"ETF",
				 "underlyingAssetClass":"EQUITY","exposureRegion":"US","fxHedged":false,"taxType":"OTHER_ETF"}""");
		long apple = create("/api/portfolio/instruments", """
				{"symbol":"AAPL","name":"Apple","market":"NASDAQ","instrumentType":"STOCK",
				 "underlyingAssetClass":"EQUITY","exposureRegion":"US","fxHedged":false,"taxType":"FOREIGN_STOCK"}""");

		create("/api/portfolio/transactions", """
				{"accountId":%d,"type":"OPENING","tradeDate":"%s","amount":50000000,"memo":"첫 기록 📈 | 줄\\n바꿈"}"""
				.formatted(bank, START));
		create("/api/portfolio/transactions", """
				{"accountId":%d,"type":"LOAN_DRAW","tradeDate":"%s","amount":2000000}""".formatted(loan, START));
		send(post("/api/portfolio/transfers"), """
				{"fromAccountId":%d,"toAccountId":%d,"tradeDate":"%s","amount":30000000}"""
				.formatted(bank, brokerage, START.plusDays(1))).andExpect(status().isCreated());
		// Enough rows for several pages: repeated headers must not break or drop a record.
		for (int day = 2; day < 82; day++) {
			create("/api/portfolio/transactions", trade(brokerage, etf, "3", String.valueOf(20000 + day), "1", day));
		}
		create("/api/portfolio/transactions", trade(brokerage, apple, "0.12345678", "231.1057", "1387.654321", 90));
		send(put("/api/portfolio/prices"), """
				{"date":"%s","items":[{"instrumentId":%d,"closePrice":23110.5}]}""".formatted(TODAY.minusDays(1), etf))
				.andExpect(status().isNoContent());
		mockMvc.perform(post("/api/portfolio/snapshots").with(csrf())).andExpect(status().isCreated());

		List<List<String>> rows = export("portfolio");

		List<LedgerTransaction> stored = transactions.findAllByOrderByTradeDateAscIdAsc();
		List<List<String>> ledger = rows.stream().filter(row -> row.size() == 17 && row.get(0).matches("\\d+")).toList();
		assertThat(ledger).hasSameSizeAs(stored);
		for (int i = 0; i < stored.size(); i++) {
			LedgerTransaction expected = stored.get(i);
			List<String> row = ledger.get(i);
			assertThat(row.subList(0, 4)).containsExactly(expected.getId().toString(), expected.getTradeDate().toString(),
					expected.getType().name(), expected.getAccountId().toString());
			assertThat(row.get(5)).isEqualTo(expected.getInstrumentId() == null ? "없음" : expected.getInstrumentId().toString());
			assertNumber(row.get(8), expected.getQuantity());
			assertNumber(row.get(9), expected.getPrice());
			assertNumber(row.get(11), expected.getFxRate());
			assertNumber(row.get(12), expected.getAmount());
			assertNumber(row.get(13), expected.getFee());
			assertNumber(row.get(14), expected.getTax());
			boolean transfer = expected.getTransferGroupId() != null;
			assertThat(row.get(15)).matches(transfer ? "\\d+" : "없음").isNotEqualTo(row.get(0));
			assertThat(row.get(16)).isEqualTo("없음"); // no dollar cash moved
		}

		// All digits survive, the name keeps its spaces and rare syllables, and a missing price is told apart from zero.
		assertThat(ledger).anySatisfy(row -> assertThat(row).contains("0.12345678", "231.1057", "1387.654321"));
		assertThat(ledger).anySatisfy(row -> assertThat(row.get(7)).isEqualTo("TIGER 미국S&P500 (긴 이름) 뷁"));
		assertThat(rows).anySatisfy(row -> assertThat(row).hasSize(18).contains("240", "23110.5", "5546520"));
		assertThat(rows).anySatisfy(row -> assertThat(row).hasSize(18).contains("NASDAQ/AAPL", "없음"));
		String text = String.join("\n", rows.stream().map(row -> String.join("|", row)).toList());
		assertThat(text).contains("첫 기록 [U+1F4C8]", "줄 바꿈").doesNotContain("비밀기관", "9876");
	}

	@Test
	void pricesAreASeparateOwnerOnlyFile() throws Exception {
		assertThat(export("prices")).anySatisfy(row -> assertThat(row.get(0)).contains("시세 이력"));
		mockMvc.perform(get("/api/portfolio/export/portfolio").with(anonymous())).andExpect(status().isUnauthorized());
	}

	@Test
	void refusesAFileThatDoesNotAddUp() {
		assertThatThrownBy(() -> PortfolioExportService.check(new ArrayList<>(), "총자산", BigDecimal.ONE, BigDecimal.TEN))
				.isInstanceOf(ResponseStatusException.class).hasMessageContaining("총자산");
	}

	private List<List<String>> export(String name) throws Exception {
		byte[] pdf = mockMvc.perform(get("/api/portfolio/export/" + name).accept(MediaType.APPLICATION_JSON))
				.andExpect(status().isOk())
				.andExpect(content().contentType(MediaType.APPLICATION_PDF))
				.andReturn().getResponse().getContentAsByteArray();
		Files.write(Path.of("build", "export-" + name + ".pdf"), pdf); // to look at after a run; build/ is not committed
		List<List<String>> rows = new ArrayList<>();
		PdfReader reader = new PdfReader(pdf);
		for (int page = 1; page <= reader.getNumberOfPages(); page++) {
			new PdfTextExtractor(reader).getTextFromPage(page).lines()
					.map(line -> Arrays.stream(line.strip().replaceFirst("^\\|", "").split("\\|")).map(String::strip).toList())
					.forEach(rows::add);
		}
		reader.close();
		return rows;
	}

	private static void assertNumber(String written, BigDecimal stored) {
		if (stored == null) {
			assertThat(written).isEqualTo("없음");
		} else {
			assertThat(new BigDecimal(written)).isEqualByComparingTo(stored);
		}
	}

	private long create(String path, String body) throws Exception {
		String response = send(post(path), body).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		return ((Number) JsonPath.read(response, "$.id")).longValue();
	}

	private ResultActions send(MockHttpServletRequestBuilder request, String body)
			throws Exception {
		return mockMvc.perform(request.with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private static String account(String name, String type) {
		return """
				{"name":"%s","institution":"비밀기관","accountNumberLast4":"9876","accountType":"%s"}""".formatted(name, type);
	}

	private static String trade(long account, long instrument, String quantity, String price, String fx, int day) {
		return """
				{"accountId":%d,"type":"BUY","tradeDate":"%s","instrumentId":%d,"quantity":%s,"price":%s,"fxRate":%s}"""
				.formatted(account, START.plusDays(day), instrument, quantity, price, fx);
	}
}
