package com.myhome.backend.domain.portfolio.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.myhome.backend.domain.portfolio.client.DartClient.DartFiling;
import com.myhome.backend.domain.portfolio.client.SecClient.SecFiling;
import com.myhome.backend.domain.portfolio.client.StockCalendarClient.CompanyEvent;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.EconomyResponse;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.Indicator;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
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
	void readsDartFilingsAndTheirText() throws Exception {
		DartClient dart = new DartClient(builder.build(), "https://dart", "key");
		server.expect(requestTo("https://dart/corpCode.xml?crtfc_key=key")).andRespond(withSuccess(zip("""
				<?xml version="1.0" encoding="UTF-8"?><result><list><corp_code>00434003</corp_code><corp_name>다코</corp_name>\
				<stock_code> </stock_code></list><list><corp_code>00126380</corp_code><corp_name>삼성전자</corp_name>\
				<stock_code>005930</stock_code></list></result>""".getBytes(StandardCharsets.UTF_8)), MediaType.APPLICATION_OCTET_STREAM));
		String list = "https://dart/list.json?crtfc_key=key&corp_code=00126380&bgn_de=20261201&page_no=%d&page_count=100&pblntf_ty=I";
		server.expect(requestTo(list.formatted(1))).andRespond(json("""
				{"status":"000","message":"정상","page_no":1,"total_page":2,"list":[{"rcept_no":"20261218800001","report_nm":"기업설명회(IR)개최(안내공시)   ",
				 "rcept_dt":"20261218","rm":"유정"}]}"""));
		server.expect(requestTo(list.formatted(2))).andRespond(json("""
				{"status":"000","message":"정상","page_no":2,"total_page":2,"list":[{"rcept_no":"20261201800001","report_nm":"현금ㆍ현물배당결정","rcept_dt":"20261201","rm":"유"}]}"""));
		server.expect(requestTo("https://dart/document.xml?crtfc_key=key&rcept_no=20261201800001")).andRespond(withSuccess(
				zip("<html><style>p{}</style><p>결산실적&nbsp;공시예정일</p>".getBytes("MS949")), MediaType.APPLICATION_OCTET_STREAM));
		server.expect(requestTo("https://dart/document.xml?crtfc_key=key&rcept_no=1")).andRespond(withSuccess(
				"<result><status>014</status><message>파일이 존재하지 않습니다.</message></result>", MediaType.APPLICATION_XML));

		assertThat(dart.findCorpCode("005935")).as("a preferred share files with its common share").isEqualTo("00126380");
		assertThat(dart.findCorpCode("999999")).isNull();
		assertThat(dart.fetchFilings("00126380", LocalDate.parse("2026-12-01"), "I")).containsExactly(
				new DartFiling("20261218800001", "기업설명회(IR)개최(안내공시)", LocalDate.parse("2026-12-18"), true),
				new DartFiling("20261201800001", "현금ㆍ현물배당결정", LocalDate.parse("2026-12-01"), false));
		assertThat(dart.fetchText("20261201800001")).contains("결산실적 공시예정일").doesNotContain("p{}");
		assertThatThrownBy(() -> dart.fetchText("1")).hasMessage("DART: 파일이 존재하지 않습니다.");
		server.verify();
	}

	@Test
	void showsTheOtherFigureWhenOneFredSeriesFails() {
		RestClient.Builder fredBuilder = RestClient.builder();
		MockRestServiceServer fred = MockRestServiceServer.bindTo(fredBuilder).ignoreExpectOrder(true).build();
		fred.expect(ExpectedCount.once(), requestTo(containsString("series_id=VIXCLS"))).andRespond(withStatus(HttpStatus.BAD_REQUEST));
		fred.expect(ExpectedCount.once(), requestTo(containsString("/series/observations"))).andRespond(json("""
				{"observations":[{"date":"2026-12-25","value":"."},{"date":"2026-12-24","value":"4.12"},{"date":"2026-12-23","value":"4.05"}]}"""));
		fred.expect(ExpectedCount.times(4), requestTo(containsString("/release/dates"))).andRespond(json("""
				{"release_dates":[{"release_id":10,"date":"2027-01-13"}]}"""));

		EconomyResponse economy = new FredClient(fredBuilder.build(), "https://fred", "key").fetch();
		assertThat(economy.indicators()).hasSize(2);
		assertThat(economy.indicators().get(0)).satisfies(item -> {
			assertThat(item.value()).isEqualByComparingTo("4.12");
			assertThat(item.previous()).isEqualByComparingTo("4.05");
			assertThat(item.date()).isEqualTo("2026-12-24");
			assertThat(item.history()).extracting(point -> point.date().toString()).containsExactly("2026-12-23", "2026-12-24");
		});
		assertThat(economy.indicators().get(1).value()).isNull();
		assertThat(economy.releases()).hasSize(4).allMatch(release -> release.date().equals(LocalDate.parse("2027-01-13")));
		assertThat(new FredClient(fredBuilder.build(), "https://fred", " ").fetch().indicators()).as("no key").isEmpty();
	}

	@Test
	void readsTheAgenciesOwnFigures() {
		RestClient.Builder agencyBuilder = RestClient.builder();
		MockRestServiceServer agency = MockRestServiceServer.bindTo(agencyBuilder).build();
		agency.expect(requestTo(containsString("markets.newyorkfed.org"))).andRespond(json("""
				{"refRates":[{"effectiveDate":"2026-12-24","targetRateFrom":4.00,"targetRateTo":4.25},
				 {"effectiveDate":"2026-12-23","targetRateFrom":4.00,"targetRateTo":4.25},{"effectiveDate":"2026-12-09","targetRateFrom":3.75,"targetRateTo":4.00},
				 {"effectiveDate":"2025-12-23","targetRateFrom":3.50,"targetRateTo":3.75}]}"""));
		agency.expect(requestTo(containsString("daily-treasury-rates.csv/2025/all"))).andRespond(withSuccess(
				"Date,\"1 Mo\",\"2 Yr\",\"10 Yr\"\n12/29/2025,4.0,3.50,4.10\n12/24/2025,4.0,3.51,4.11\n", MediaType.TEXT_PLAIN));
		agency.expect(requestTo(containsString("daily-treasury-rates.csv/2026/all"))).andRespond(withSuccess(
				"Date,\"1 Mo\",\"1.5 Month\",\"2 Yr\",\"10 Yr\"\n12/28/2026,4.36,4.45,4.85,5.04\n12/24/2026,4.35,4.44,4.86,5.03\n", MediaType.TEXT_PLAIN));
		agency.expect(requestTo("https://api.bls.gov/publicAPI/v1/timeseries/data/")).andRespond(json("""
				{"status":"REQUEST_SUCCEEDED","Results":{"series":[
				 {"seriesID":"CUUR0000SA0","data":[{"year":"2026","period":"M11","value":"336.040"},{"year":"2026","period":"M10","value":"337.511"},
				  {"year":"2025","period":"M11","value":"324.122"},{"year":"2025","period":"M10","value":"-"},{"year":"2024","period":"M11","value":"315.493"}]},
				 {"seriesID":"CUUR0000SA0L1E","data":[{"year":"2026","period":"M11","value":"103"},{"year":"2025","period":"M11","value":"100"}]},
				 {"seriesID":"LNS14000000","data":[{"year":"2026","period":"M11","value":"4.0"},{"year":"2026","period":"M10","value":"4.1"}]},
				 {"seriesID":"CES0000000001","data":[{"year":"2026","period":"M11","value":"159209"},{"year":"2026","period":"M10","value":"159215"}]}]}}"""));

		UsEconomyClient economy = new UsEconomyClient(agencyBuilder.build(), Clock.fixed(Instant.parse("2026-12-29T09:00:00Z"), ZoneOffset.UTC));
		List<Indicator> items = economy.fetch();
		assertThat(items).extracting(item -> item.value().toPlainString()).containsExactly("4.25", "4.85", "5.04", "3.7", "3.0", "4.0", "-6");
		assertThat(items).extracting(Indicator::previous).as("October 2025 was never published, so October 2026 has no yearly change")
				.containsExactly(new BigDecimal("4.0"), new BigDecimal("4.86"), new BigDecimal("5.03"), null, null, new BigDecimal("4.1"), null);
		assertThat(items.get(0).yearAgo()).isEqualByComparingTo("3.75");
		assertThat(items.get(1).yearAgo()).as("last trading day on or before").isEqualByComparingTo("3.51");
		assertThat(items.get(3).yearAgo()).isEqualByComparingTo("2.7");
		assertThat(items.get(0).history()).extracting(point -> point.date().toString())
				.as("a year, oldest first").containsExactly("2026-12-09", "2026-12-23", "2026-12-24");
		assertThat(items.get(3).history()).extracting(point -> point.date().toString()).containsExactly("2025-11-01", "2026-11-01");
		assertThat(economy.fetch()).as("kept: another request would fail the test").isEqualTo(items);
		agency.verify();
	}

	@Test
	void readsTheFedsMeetingDates() {
		RestClient.Builder fedBuilder = RestClient.builder();
		MockRestServiceServer fed = MockRestServiceServer.bindTo(fedBuilder).build();
		String row = "<div class=\"fomc-meeting__month col\"><strong>%s</strong></div>\n <div class=\"fomc-meeting__date col\">%s</div>";
		fed.expect(ExpectedCount.once(), requestTo(containsString("fomccalendars.htm"))).andRespond(withSuccess(
				"<h4>2027 FOMC Meetings</h4>" + row.formatted("October", "26-27") + "<p>Monetary Policy Strategy Meeting</p>"
						+ row.formatted("November", "16-17*") + "<h4>2026 FOMC Meetings</h4>" + row.formatted("April/May", "30-1")
						+ row.formatted("August", "22 (notation vote)"), MediaType.TEXT_HTML));
		fed.expect(ExpectedCount.times(2), requestTo(containsString("fomccalendars.htm"))).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
		Clock clock = mock(Clock.class);
		FomcCalendar calendar = new FomcCalendar(fedBuilder.build(), clock);
		when(clock.instant()).thenReturn(Instant.parse("2026-04-30T17:00:00Z"));
		assertThat(calendar.next()).isEqualTo("2026-05-01T18:00:00Z");
		when(clock.instant()).thenReturn(Instant.parse("2026-05-01T18:00:00Z"));
		assertThat(calendar.next()).as("page down: the known dates stay, October decides nothing, winter time is an hour later").isEqualTo("2027-11-17T19:00:00Z");
		when(clock.instant()).thenReturn(Instant.parse("2027-11-18T00:00:00Z"));
		assertThat(calendar.next()).as("no later date known").isNull();
		fed.verify();
	}

	private static byte[] zip(byte[] content) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			zip.putNextEntry(new ZipEntry("a.xml"));
			zip.write(content);
		}
		return bytes.toByteArray();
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
