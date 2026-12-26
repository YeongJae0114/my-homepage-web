package com.myhome.backend.domain.portfolio.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.myhome.backend.domain.portfolio.client.KisClient.KisDailyPrice;
import com.myhome.backend.domain.portfolio.client.KisClient.KisRankedStock;
import com.myhome.backend.domain.portfolio.client.KisClient.KisValuation;
import com.myhome.backend.domain.portfolio.client.KisTokenStore.CachedToken;
import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Fixtures follow the providers' documented response shapes; re-check against real responses once keys exist. */
class MarketDataClientsTest {

	@Test
	void kisIssuesOneTokenAndParsesDomesticAndOverseasQuotes() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://kis.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(once(), requestTo("https://kis.test/oauth2/tokenP"))
				.andExpect(method(HttpMethod.POST))
				.andExpect(jsonPath("$.grant_type").value("client_credentials"))
				.andExpect(jsonPath("$.appkey").value("app-key"))
				.andRespond(withSuccess("""
						{"access_token":"token-1","token_type":"Bearer","expires_in":86400}""", MediaType.APPLICATION_JSON));
		server.expect(requestTo(startsWith("https://kis.test/uapi/domestic-stock/v1/quotations/inquire-price")))
				.andExpect(queryParam("FID_INPUT_ISCD", "069500"))
				.andExpect(header("authorization", "Bearer token-1"))
				.andExpect(header("appkey", "app-key"))
				.andExpect(header("tr_id", "FHKST01010100"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg_cd":"MCA00000","msg1":"정상처리 되었습니다.",
						 "output":{"stck_prpr":"35250","prdy_vrss":"150"}}""", MediaType.APPLICATION_JSON));
		server.expect(requestTo(startsWith("https://kis.test/uapi/overseas-price/v1/quotations/price")))
				.andExpect(queryParam("EXCD", "NAS"))
				.andExpect(queryParam("SYMB", "AAPL"))
				.andExpect(header("tr_id", "HHDFS00000300"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상처리 되었습니다.","output":{"rsym":"DNASAAPL","last":"190.1200"}}""",
						MediaType.APPLICATION_JSON));

		KisClient client = new KisClient(new PortfolioProperties.Kis("https://kis.test", "app-key", "app-secret"), builder.build());

		assertThat(client.fetchDomesticPrice("069500")).isEqualByComparingTo("35250");
		assertThat(client.fetchOverseasPrice(Market.NASDAQ, "AAPL")).isEqualByComparingTo("190.12");
		server.verify(); // the second quote reused the cached token
	}

	/** Paths, ids and fields as in the official samples (koreainvestment/open-trading-api). */
	@Test
	void kisReadsRealIndexLevelsAndTheDollar() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://kis.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(once(), requestTo("https://kis.test/oauth2/tokenP"))
				.andRespond(withSuccess("""
						{"access_token":"token-index","token_type":"Bearer","expires_in":86400}""", MediaType.APPLICATION_JSON));
		server.expect(requestTo(startsWith("https://kis.test/uapi/domestic-stock/v1/quotations/inquire-index-price")))
				.andExpect(queryParam("FID_COND_MRKT_DIV_CODE", "U"))
				.andExpect(queryParam("FID_INPUT_ISCD", "0001"))
				.andExpect(header("tr_id", "FHPUP02100000"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상","output":{"bstp_nmix_prpr":"4120.35","bstp_nmix_prdy_ctrt":"0.80"}}""",
						MediaType.APPLICATION_JSON));
		server.expect(requestTo(startsWith("https://kis.test/uapi/overseas-price/v1/quotations/inquire-daily-chartprice")))
				.andExpect(queryParam("FID_COND_MRKT_DIV_CODE", "N"))
				.andExpect(queryParam("FID_INPUT_ISCD", "COMP"))
				.andExpect(header("tr_id", "FHKST03030100"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상","output1":{"ovrs_nmix_prpr":"23840.12","prdy_ctrt":"-0.40"},
						 "output2":[{"stck_bsop_date":"20261222","ovrs_nmix_prpr":"23840.12"}]}""", MediaType.APPLICATION_JSON));
		server.expect(requestTo(startsWith("https://kis.test/uapi/overseas-price/v1/quotations/inquire-daily-chartprice")))
				.andExpect(queryParam("FID_COND_MRKT_DIV_CODE", "X"))
				.andExpect(queryParam("FID_INPUT_ISCD", "FX@KRW"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상","output1":{"ovrs_nmix_prpr":"1452.30","prdy_ctrt":"0.30"},"output2":[]}""",
						MediaType.APPLICATION_JSON));

		KisClient client = new KisClient(new PortfolioProperties.Kis("https://kis.test", "app-key", "app-secret"), builder.build());

		assertThat(client.fetchDomesticIndex("0001").price()).isEqualByComparingTo("4120.35");
		assertThat(client.fetchOverseasIndex("COMP").dailyChangePct()).isEqualByComparingTo("-0.40");
		assertThat(client.fetchWonPerDollar().price()).isEqualByComparingTo("1452.30");
		server.verify();
	}

	/** Paths, ids and fields as in the official samples (koreainvestment/open-trading-api). */
	@Test
	void kisReadsValuationAndTreatsZeroAsMissing() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://kis.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(once(), requestTo("https://kis.test/oauth2/tokenP"))
				.andRespond(withSuccess("""
						{"access_token":"token-value","token_type":"Bearer","expires_in":86400}""", MediaType.APPLICATION_JSON));
		server.expect(requestTo(startsWith("https://kis.test/uapi/domestic-stock/v1/quotations/inquire-price")))
				.andExpect(header("tr_id", "FHKST01010100"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상","output":{"stck_prpr":"35250","per":"0.00","pbr":"0.00",
						 "w52_hgpr":"36,000","w52_lwpr":"28000"}}""", MediaType.APPLICATION_JSON));
		server.expect(requestTo(startsWith("https://kis.test/uapi/overseas-price/v1/quotations/price-detail")))
				.andExpect(queryParam("EXCD", "NAS"))
				.andExpect(queryParam("SYMB", "AAPL"))
				.andExpect(header("tr_id", "HHDFS76200200"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상","output":{"last":"190.12","perx":"31.20","pbrx":"45.10","h52p":"210.5","l52p":"150.25"}}""",
						MediaType.APPLICATION_JSON));

		KisClient client = new KisClient(new PortfolioProperties.Kis("https://kis.test", "app-key", "app-secret"), builder.build());

		assertThat(client.fetchValuation(Market.KRX, "069500"))
				.isEqualTo(new KisValuation(null, null, new BigDecimal("36000"), new BigDecimal("28000")));
		assertThat(client.fetchValuation(Market.NASDAQ, "AAPL")).isEqualTo(new KisValuation(
				new BigDecimal("31.20"), new BigDecimal("45.10"), new BigDecimal("210.5"), new BigDecimal("150.25")));
		server.verify();
	}

	@Test
	void kisParsesDomesticAndOverseasDailyChartsForBackfill() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://kis.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(once(), requestTo("https://kis.test/oauth2/tokenP"))
				.andRespond(withSuccess("""
						{"access_token":"token-daily","token_type":"Bearer","expires_in":86400}""", MediaType.APPLICATION_JSON));
		server.expect(requestTo(startsWith("https://kis.test/uapi/domestic-stock/v1/quotations/inquire-daily-itemchartprice")))
				.andExpect(queryParam("FID_INPUT_ISCD", "360750"))
				.andExpect(header("tr_id", "FHKST03010100"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상","output2":[
						  {"stck_bsop_date":"20261216","stck_clpr":"23215","stck_oprc":"23110","stck_hgpr":"23300","stck_lwpr":"23090"},
						  {"stck_bsop_date":"20261215","stck_clpr":"23100"}
						]}""", MediaType.APPLICATION_JSON));
		server.expect(requestTo(startsWith("https://kis.test/uapi/overseas-price/v1/quotations/dailyprice")))
				.andExpect(queryParam("EXCD", "NAS"))
				.andExpect(queryParam("SYMB", "QQQ"))
				.andExpect(header("tr_id", "HHDFS76240000"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상","output2":[
						  {"xymd":"20261216","clos":"520.50","open":"515.00","high":"522.10","low":"514.30"},
						  {"xymd":"20261210","clos":"510.00"}
						]}""", MediaType.APPLICATION_JSON));

		KisClient client = new KisClient(new PortfolioProperties.Kis("https://kis.test", "app-key", "app-secret"), builder.build());

		assertThat(client.fetchDomesticDailyPrices("360750", LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 16)))
				.containsExactly(
						new KisDailyPrice(LocalDate.of(2026, 12, 15), new BigDecimal("23100")),
						new KisDailyPrice(LocalDate.of(2026, 12, 16), new BigDecimal("23215"),
								new BigDecimal("23110"), new BigDecimal("23300"), new BigDecimal("23090")));
		assertThat(client.fetchOverseasDailyPrices(Market.NASDAQ, "QQQ", LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 16)))
				.containsExactly(new KisDailyPrice(LocalDate.of(2026, 12, 16), new BigDecimal("520.50"),
						new BigDecimal("515.00"), new BigDecimal("522.10"), new BigDecimal("514.30")));
		server.verify();
	}

	@Test
	void kisTopTradedRankingsFilterOutPennyStocksSpacsAndLeveragedEtfs() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://kis.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(once(), requestTo("https://kis.test/oauth2/tokenP"))
				.andRespond(withSuccess("""
						{"access_token":"token-rank","token_type":"Bearer","expires_in":86400}""", MediaType.APPLICATION_JSON));
		server.expect(requestTo(startsWith("https://kis.test/uapi/domestic-stock/v1/quotations/volume-rank")))
				.andExpect(header("tr_id", "FHPST01710000"))
				.andExpect(queryParam("FID_BLNG_CLS_CODE", "3"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상","output":[
						  {"mksc_shrn_iscd":"122630","hts_kor_isnm":"KODEX 레버리지","stck_prpr":"18000","prdy_ctrt":"2.10","acml_tr_pbmn":"900000000000"},
						  {"mksc_shrn_iscd":"999990","hts_kor_isnm":"미래에셋스팩10호","stck_prpr":"6000","prdy_ctrt":"12.00","acml_tr_pbmn":"50000000000"},
						  {"mksc_shrn_iscd":"888880","hts_kor_isnm":"동전테마주","stck_prpr":"1200","prdy_ctrt":"29.90","acml_tr_pbmn":"80000000000"},
						  {"mksc_shrn_iscd":"000660","hts_kor_isnm":"SK하이닉스","stck_prpr":"185000","prdy_ctrt":"3.80","acml_tr_pbmn":"650000000000"},
						  {"mksc_shrn_iscd":"005930","hts_kor_isnm":"삼성전자","stck_prpr":"54000","prdy_ctrt":"-2.40","acml_tr_pbmn":"520000000000"}
						]}""", MediaType.APPLICATION_JSON));
		server.expect(requestTo(startsWith("https://kis.test/uapi/overseas-stock/v1/ranking/trade-pbmn")))
				.andExpect(header("tr_id", "HHDFS76320010"))
				.andExpect(queryParam("EXCD", "NAS"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상","output2":[
						  {"symb":"TQQQ","name":"프로셰어즈 울트라프로 QQQ","ename":"PROSHARES ULTRAPRO QQQ","last":"80.00","rate":"3.50","tamt":"4000000000"},
						  {"symb":"PENN","name":"페니스톡","ename":"PENNY INC","last":"4.20","rate":"45.00","tamt":"500000000"},
						  {"symb":"NVDA","name":"엔비디아","ename":"NVIDIA CORP","last":"135.50","rate":"4.10","tamt":"28000000000"},
						  {"symb":"TSLA","name":"테슬라","ename":"TESLA INC","last":"410.00","rate":"-3.20","tamt":"19000000000"}
						]}""", MediaType.APPLICATION_JSON));

		KisClient client = new KisClient(new PortfolioProperties.Kis("https://kis.test", "app-key", "app-secret"), builder.build());

		List<KisRankedStock> kr = client.fetchDomesticTopTraded(5);
		assertThat(kr).extracting(KisRankedStock::symbol).containsExactly("000660", "005930");

		List<KisRankedStock> us = client.fetchOverseasTopTraded(Market.NASDAQ, 5);
		assertThat(us).extracting(KisRankedStock::symbol).containsExactly("NVDA", "TSLA");
		server.verify();
	}

	@Test
	void kisReusesPersistedTokenAcrossRestartsAndInvalidatesOnKeyChange() {
		Clock clock = Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC);
		MapTokenStore store = new MapTokenStore();
		String key1Fingerprint = KisClient.fingerprint("https://kis.test", "app-key-1");
		store.save(KisClient.PROVIDER_ID, new CachedToken(key1Fingerprint, "persisted-token", clock.instant().plusSeconds(7200)));

		// First client (simulating a freshly restarted container) must reuse the DB token without calling /oauth2/tokenP.
		RestClient.Builder builder1 = RestClient.builder().baseUrl("https://kis.test");
		MockRestServiceServer server1 = MockRestServiceServer.bindTo(builder1).build();
		server1.expect(once(), requestTo(startsWith("https://kis.test/uapi/domestic-stock/v1/quotations/inquire-price")))
				.andExpect(header("authorization", "Bearer persisted-token"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상","output":{"stck_prpr":"21450"}}""", MediaType.APPLICATION_JSON));

		KisClient restarted = new KisClient(
				new PortfolioProperties.Kis("https://kis.test", "app-key-1", "secret-1"),
				builder1.build(), store, clock);
		assertThat(restarted.fetchDomesticPrice("360750")).isEqualByComparingTo("21450");
		server1.verify();

		// Rotating the appKey invalidates the cached fingerprint and triggers a fresh token issuance.
		RestClient.Builder builder2 = RestClient.builder().baseUrl("https://kis.test");
		MockRestServiceServer server2 = MockRestServiceServer.bindTo(builder2).build();
		server2.expect(once(), requestTo("https://kis.test/oauth2/tokenP"))
				.andExpect(jsonPath("$.appkey").value("app-key-2"))
				.andRespond(withSuccess("""
						{"access_token":"rotated-token","expires_in":86400}""", MediaType.APPLICATION_JSON));
		server2.expect(once(), requestTo(startsWith("https://kis.test/uapi/domestic-stock/v1/quotations/inquire-price")))
				.andExpect(header("authorization", "Bearer rotated-token"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상","output":{"stck_prpr":"21500"}}""", MediaType.APPLICATION_JSON));

		KisClient rotated = new KisClient(
				new PortfolioProperties.Kis("https://kis.test", "app-key-2", "secret-2"),
				builder2.build(), store, clock);
		assertThat(rotated.fetchDomesticPrice("360750")).isEqualByComparingTo("21500");
		assertThat(store.find(KisClient.PROVIDER_ID)).get()
				.extracting(CachedToken::accessToken)
				.isEqualTo("rotated-token");
		server2.verify();
	}

	@Test
	void kisReissuesTokenOnceOnExpiredErrorCodeOrUnauthorized() {
		Clock clock = Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC);
		MapTokenStore store = new MapTokenStore();
		String fp = KisClient.fingerprint("https://kis.test", "app-key");
		store.save(KisClient.PROVIDER_ID, new CachedToken(fp, "stale-token", clock.instant().plusSeconds(7200)));

		RestClient.Builder builder = RestClient.builder().baseUrl("https://kis.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		// 1st attempt returns KIS HTTP 500 with EGW00123 expired token error body
		server.expect(once(), requestTo(startsWith("https://kis.test/uapi/domestic-stock/v1/quotations/inquire-price")))
				.andExpect(header("authorization", "Bearer stale-token"))
				.andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
						.contentType(MediaType.APPLICATION_JSON)
						.body("""
								{"rt_cd":"1","msg_cd":"EGW00123","msg1":"기간이 만료된 token 입니다."}"""));
		server.expect(once(), requestTo("https://kis.test/oauth2/tokenP"))
				.andRespond(withSuccess("""
						{"access_token":"fresh-token","expires_in":86400}""", MediaType.APPLICATION_JSON));
		server.expect(once(), requestTo(startsWith("https://kis.test/uapi/domestic-stock/v1/quotations/inquire-price")))
				.andExpect(header("authorization", "Bearer fresh-token"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상","output":{"stck_prpr":"36100"}}""", MediaType.APPLICATION_JSON));

		// Also verify HTTP 401 on overseas quote triggers a single reissue + retry
		server.expect(once(), requestTo(startsWith("https://kis.test/uapi/overseas-price/v1/quotations/price")))
				.andExpect(header("authorization", "Bearer fresh-token"))
				.andRespond(withStatus(HttpStatus.UNAUTHORIZED));
		server.expect(once(), requestTo("https://kis.test/oauth2/tokenP"))
				.andRespond(withSuccess("""
						{"access_token":"fresh-token-2","expires_in":86400}""", MediaType.APPLICATION_JSON));
		server.expect(once(), requestTo(startsWith("https://kis.test/uapi/overseas-price/v1/quotations/price")))
				.andExpect(header("authorization", "Bearer fresh-token-2"))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상","output":{"last":"225.40"}}""", MediaType.APPLICATION_JSON));

		KisClient client = new KisClient(
				new PortfolioProperties.Kis("https://kis.test", "app-key", "app-secret"),
				builder.build(), store, clock);

		assertThat(client.fetchDomesticPrice("069500")).isEqualByComparingTo("36100");
		assertThat(client.fetchOverseasPrice(Market.NASDAQ, "AAPL")).isEqualByComparingTo("225.40");
		server.verify();
	}

	@Test
	void kisRetriesOnRateLimitAndSurfacesKisErrorMessageOnFailure() {
		Clock clock = Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC);
		MapTokenStore store = new MapTokenStore();
		String fp = KisClient.fingerprint("https://kis.test", "app-key");
		store.save(KisClient.PROVIDER_ID, new CachedToken(fp, "valid-token", clock.instant().plusSeconds(7200)));

		RestClient.Builder builder = RestClient.builder().baseUrl("https://kis.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		// Rate-limited (EGW00201) on first call -> retries and succeeds
		server.expect(once(), requestTo(startsWith("https://kis.test/uapi/domestic-stock/v1/quotations/inquire-price")))
				.andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
						.contentType(MediaType.APPLICATION_JSON)
						.body("""
								{"rt_cd":"1","msg_cd":"EGW00201","msg1":"초당 거래건수를 초과하였습니다."}"""));
		server.expect(once(), requestTo(startsWith("https://kis.test/uapi/domestic-stock/v1/quotations/inquire-price")))
				.andRespond(withSuccess("""
						{"rt_cd":"0","msg1":"정상","output":{"stck_prpr":"264500"}}""", MediaType.APPLICATION_JSON));
		// Non-retryable HTTP 500 preserves msg_cd and msg1 in exception message
		server.expect(once(), requestTo(startsWith("https://kis.test/uapi/domestic-stock/v1/quotations/inquire-price")))
				.andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
						.contentType(MediaType.APPLICATION_JSON)
						.body("""
								{"rt_cd":"1","msg_cd":"EGW00999","msg1":"기타 오류"}"""));

		KisClient client = new KisClient(
				new PortfolioProperties.Kis("https://kis.test", "app-key", "app-secret"),
				builder.build(), store, clock, 0L);

		assertThat(client.fetchDomesticPrice("005380")).isEqualByComparingTo("264500");
		assertThatThrownBy(() -> client.fetchDomesticPrice("005380"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("EGW00999")
				.hasMessageContaining("기타 오류");
		server.verify();
	}

	@Test
	void kisErrorOrMissingPriceIsRejected() {
		assertThatThrownBy(() -> KisClient.priceFrom(new KisClient.QuoteResponse("1", "조회 실패", Map.of()), "stck_prpr", "069500"))
				.hasMessageContaining("조회 실패");
		assertThatThrownBy(() -> KisClient.priceFrom(
				new KisClient.QuoteResponse("0", "정상", Map.of("last", "")), "last", "AAPL"))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void keximParsesBaseRatesAndNormalizesPerHundredQuotes() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://kexim.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(requestTo(startsWith("https://kexim.test/site/program/financial/exchangeJSON")))
				.andExpect(queryParam("authkey", "secret-key"))
				.andExpect(queryParam("searchdate", "20261106"))
				.andExpect(queryParam("data", "AP01"))
				.andRespond(withSuccess("""
						[{"result":1,"cur_unit":"USD","cur_nm":"미국 달러","deal_bas_r":"1,383.5"},
						 {"result":1,"cur_unit":"JPY(100)","cur_nm":"일본 옌","deal_bas_r":"912.34"},
						 {"result":1,"cur_unit":"KRW","cur_nm":"한국 원","deal_bas_r":"1"}]""", MediaType.APPLICATION_JSON));

		Map<String, BigDecimal> rates = keximClient(builder).fetchRates(LocalDate.of(2026, 11, 6));

		assertThat(rates).containsOnlyKeys("USD", "JPY");
		assertThat(rates.get("USD")).isEqualByComparingTo("1383.5");
		assertThat(rates.get("JPY")).isEqualByComparingTo("9.1234");
	}

	@Test
	void keximHolidayIsEmptyAndFailuresNeverLeakTheKey() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://kexim.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(requestTo(startsWith("https://kexim.test/"))).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
		server.expect(requestTo(startsWith("https://kexim.test/"))).andRespond(withServerError());
		KeximFxClient client = keximClient(builder);

		assertThat(client.fetchRates(LocalDate.of(2026, 11, 7))).isEmpty();
		assertThatThrownBy(() -> client.fetchRates(LocalDate.of(2026, 11, 9)))
				.isInstanceOf(IllegalStateException.class)
				.satisfies(exception -> assertThat(exception.getMessage()).doesNotContain("secret-key"));
		assertThat(KeximFxClient.redact("GET https://x/?authkey=secret-key&data=AP01")).doesNotContain("secret-key");
	}

	private static KeximFxClient keximClient(RestClient.Builder builder) {
		return new KeximFxClient(new PortfolioProperties.Kexim("https://kexim.test", "secret-key"), builder.build());
	}

	private static final class MapTokenStore implements KisTokenStore {
		private final Map<String, CachedToken> tokens = new HashMap<>();

		@Override
		public Optional<CachedToken> find(String provider) {
			return Optional.ofNullable(tokens.get(provider));
		}

		@Override
		public void save(String provider, CachedToken token) {
			tokens.put(provider, token);
		}

		@Override
		public void delete(String provider) {
			tokens.remove(provider);
		}
	}
}
