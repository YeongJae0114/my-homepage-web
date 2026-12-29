package com.myhome.backend.domain.portfolio.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.myhome.backend.domain.portfolio.client.SecClient.SecFiling;
import com.myhome.backend.domain.portfolio.client.StockCalendarClient.CompanyEvent;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Shapes copied from the real answers of 2026-12-29. */
class StockSourcesTest {

	private final RestClient.Builder builder = RestClient.builder();
	private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

	@Test
	void readsSecFilingsAndTheirText() {
		SecClient sec = new SecClient(builder.build(), "https://data", "https://www");
		server.expect(requestTo("https://www/files/company_tickers.json")).andRespond(json("""
				{"0":{"cik_str":1045810,"ticker":"NVDA","title":"NVIDIA CORP"},"1":{"cik_str":1067983,"ticker":"BRK-B","title":"B"}}"""));
		server.expect(requestTo("https://data/submissions/CIK0001045810.json")).andRespond(json("""
				{"filings":{"recent":{"accessionNumber":["0001045810-26-000088","x-2"],"form":["8-K","4"],"items":["2.02,9.01",""],
				 "acceptanceDateTime":["2026-11-18T02:20:51.000Z","2026-11-17T21:20:51.000Z"],"reportDate":["2026-11-17",""],
				 "primaryDocument":["nvda.htm",""]}}}"""));
		server.expect(requestTo("https://www/Archives/edgar/data/1045810/000104581026000088/index.json")).andRespond(json("""
				{"directory":{"item":[{"name":"R1.htm"},{"name":"nvda.htm"},{"name":"0001045810-26-000088-index.html"},{"name":"q3pr.htm"}]}}"""));
		server.expect(requestTo("https://www/Archives/edgar/data/1045810/000104581026000088/nvda.htm"))
				.andRespond(withSuccess("<style>p{}</style><p>Item&nbsp;2.02 &amp; more</p>", MediaType.TEXT_HTML));
		server.expect(requestTo("https://www/Archives/edgar/data/1045810/000104581026000088/q3pr.htm"))
				.andRespond(withSuccess("<p>Revenue up</p>", MediaType.TEXT_HTML));

		assertThat(sec.findCik("BRK.B")).isEqualTo("0001067983");
		assertThat(sec.findCik("SPY")).isNull();
		List<SecFiling> filings = sec.fetchFilings(sec.findCik("NVDA"));
		assertThat(filings).hasSize(2);
		assertThat(filings.get(0).filedOn()).as("New York date").isEqualTo("2026-11-17");
		assertThat(filings.get(1).reportDate()).isNull();
		assertThat(sec.fetchText("0001045810", "0001045810-26-000088")).contains("Item 2.02 & more", "Revenue up").doesNotContain("p{}");
		server.verify();
	}

	@Test
	void stopsAskingTheSecWhenItIsBlocked() {
		SecClient sec = new SecClient(builder.build(), "https://data", "https://www");
		server.expect(requestTo("https://data/submissions/CIK1.json")).andRespond(withStatus(HttpStatus.FORBIDDEN));
		server.expect(requestTo("https://www/files/company_tickers.json")).andRespond(json("{\"0\":{\"cik_str\":1,\"ticker\":\"A\"}}"));
		assertThatThrownBy(() -> sec.fetchFilings("1")).hasMessageContaining("HTTP 403");
		// A second request would fail the test: the server expects only one.
		assertThatThrownBy(() -> sec.fetchFilings("1")).hasMessageContaining("쉬는 중");
		assertThat(sec.findCik("A")).as("the other address still answers").isEqualTo("0000000001");
		server.verify();
	}

	@Test
	void readsEarningsCalendarsAndCompanyFeeds() {
		StockCalendarClient calendar = new StockCalendarClient(builder.build(), "https://alpha", "key");
		server.expect(requestTo("https://alpha/query?function=EARNINGS_CALENDAR&horizon=3month&apikey=key")).andRespond(withSuccess("""
				symbol,name,reportDate,fiscalDateEnding,estimate,currency,timeOfTheDay
				KO,"Coca-Cola, Inc",2027-02-10,2026-12-31,0.55,USD,pre-market
				""", MediaType.TEXT_PLAIN));
		server.expect(requestTo("https://investor.nvidia.com/rss/event.aspx")).andRespond(withSuccess("""
				<rss><channel><title>NVIDIA</title><item><title>1/6/2027 : Investor and Financial Analyst Q&amp;A</title><guid>1</guid>\
				<link>https://investor.nvidia.com/a</link></item></channel></rss>""", MediaType.APPLICATION_XML));

		assertThat(calendar.alphaVantageEarningsDate("KO")).isEqualTo("2027-02-10");
		assertThat(calendar.alphaVantageEarningsDate("NVDA")).as("one download covers everyone").isNull();
		assertThat(calendar.companyEvents("NVDA")).containsExactly(new CompanyEvent(
				LocalDate.parse("2027-01-06"), "Investor and Financial Analyst Q&A", "https://investor.nvidia.com/a"));
		assertThat(calendar.companyEvents("KO")).isEmpty();
		server.verify();
	}

	@Test
	void readsBrokerDates() {
		assertThat(KisClient.rowDate(Map.of("d", "2027/01/15"), "d")).isEqualTo("2027-01-15");
		assertThat(KisClient.rowDate(Map.of("d", "00000000"), "d")).isNull();
		assertThat(KisClient.rowDate(Map.of(), "d")).isNull();
	}

	private static org.springframework.test.web.client.ResponseCreator json(String body) {
		return withSuccess(body, MediaType.APPLICATION_JSON);
	}
}
