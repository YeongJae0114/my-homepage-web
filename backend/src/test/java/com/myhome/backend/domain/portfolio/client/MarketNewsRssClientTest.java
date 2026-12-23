package com.myhome.backend.domain.portfolio.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient.FeedSource;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient.NewsHeadline;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient.StockNewsQuery;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class MarketNewsRssClientTest {

	@Test
	void fetchesDeduplicatesFiltersOldHeadlinesAndPrioritizesHoldings() {
		Instant now = Instant.parse("2026-12-16T22:45:00Z"); // 2026-12-17 07:45 KST
		Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);

		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();

		String globalFeed = """
				<?xml version="1.0" encoding="UTF-8"?>
				<rss version="2.0"><channel>
				  <item>
				    <title><![CDATA[나스닥 1.2% 상승…AI 반도체 강세]]></title>
				    <description><![CDATA[<p>엔비디아 &amp; 브로드컴 상승</p>]]></description>
				    <pubDate>Wed, 16 Dec 2026 21:30:00 GMT</pubDate>
				  </item>
				  <item>
				    <title>현대차 북미 로봇 공장 투자 확대 발표</title>
				    <description>현대차가 북미 생산라인에 휴머노이드 로봇을 확대 투입한다.</description>
				    <pubDate>Wed, 16 Dec 2026 18:00:00 GMT</pubDate>
				  </item>
				  <item>
				    <title>사흘 전 오래된 기사</title>
				    <description>필터링 되어야 함</description>
				    <pubDate>Sun, 13 Dec 2026 10:00:00 GMT</pubDate>
				  </item>
				</channel></rss>
				""";

		String krFeed = """
				<?xml version="1.0" encoding="UTF-8"?>
				<rss version="2.0"><channel>
				  <item>
				    <title>나스닥 1.2% 상승…AI 반도체 강세</title>
				    <description>중복 제목 기사</description>
				    <pubDate>Wed, 16 Dec 2026 21:35:00 GMT</pubDate>
				  </item>
				  <item>
				    <title>코스피 외국인 순매수 전환 기대</title>
				    <description>환율 안정세에 외인 수급 유입 전망</description>
				    <pubDate>Wed, 16 Dec 2026 22:00:00 GMT</pubDate>
				  </item>
				</channel></rss>
				""";

		server.expect(once(), requestTo("https://rss.test/global"))
				.andRespond(withSuccess(globalFeed, MediaType.APPLICATION_XML));
		server.expect(once(), requestTo("https://rss.test/kr"))
				.andRespond(withSuccess(krFeed, MediaType.APPLICATION_XML));
		server.expect(once(), requestTo("https://rss.test/broken"))
				.andRespond(withServerError());

		MarketNewsRssClient client = new MarketNewsRssClient(
				builder.build(),
				List.of(
						new FeedSource("한경 글로벌마켓", "https://rss.test/global"),
						new FeedSource("매경 증권", "https://rss.test/kr"),
						new FeedSource("장애 피드", "https://rss.test/broken")),
				fixedClock);

		List<NewsHeadline> headlines = client.fetchOvernightHeadlines(List.of("현대차", "TIGER 미국S&P500"));

		assertThat(headlines).hasSize(3);
		// Holding-matched headline ("현대차") must come first despite being older than the others
		assertThat(headlines.get(0).title()).contains("현대차");
		assertThat(headlines.get(1).title()).contains("코스피");
		assertThat(headlines.get(2).title()).contains("나스닥");
		assertThat(headlines.get(2).summary()).isEqualTo("엔비디아 & 브로드컴 상승");
		server.verify();
	}

	@Test
	void separatesUsWsjAndKrHankyungFeedsAndMatchesEnglishHoldingKeywords() {
		Instant now = Instant.parse("2026-12-16T22:45:00Z");
		Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);

		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();

		String wsjFeed = """
				<?xml version="1.0" encoding="UTF-8"?>
				<rss version="2.0"><channel>
				  <item>
				    <title>Oil Prices Edge Higher Ahead of Fed</title>
				    <description>Energy markets steady.</description>
				    <pubDate>Wed, 16 Dec 2026 22:10:00 GMT</pubDate>
				  </item>
				  <item>
				    <title>Hyundai Expands US Robotics Factory Output</title>
				    <description>Auto maker boosts humanoid robot investment.</description>
				    <pubDate>Wed, 16 Dec 2026 20:00:00 GMT</pubDate>
				  </item>
				</channel></rss>
				""";

		String krFeed = """
				<?xml version="1.0" encoding="UTF-8"?>
				<rss version="2.0"><channel>
				  <item>
				    <title>코스피 외국인 순매수 전환</title>
				    <description>반도체·자동차 강세</description>
				    <pubDate>Wed, 16 Dec 2026 22:00:00 GMT</pubDate>
				  </item>
				</channel></rss>
				""";

		server.expect(once(), requestTo("https://wsj.test/markets"))
				.andRespond(withSuccess(wsjFeed, MediaType.APPLICATION_XML));
		server.expect(once(), requestTo("https://hk.test/finance"))
				.andRespond(withSuccess(krFeed, MediaType.APPLICATION_XML));

		MarketNewsRssClient client = new MarketNewsRssClient(
				builder.build(),
				List.of(new FeedSource("WSJ Markets", "https://wsj.test/markets", 4)),
				List.of(new FeedSource("한경 증권", "https://hk.test/finance", 6)),
				fixedClock);

		List<NewsHeadline> us = client.fetchUsMarketHeadlines(List.of("현대차"));
		assertThat(us).hasSize(2);
		// Cross-language hint: "현대차" prioritizes "Hyundai" WSJ headline first!
		assertThat(us.get(0).title()).contains("Hyundai");
		assertThat(us.get(0).source()).isEqualTo("WSJ Markets");

		List<NewsHeadline> kr = client.fetchKrMarketHeadlines(List.of("현대차"));
		assertThat(kr).hasSize(1);
		assertThat(kr.get(0).source()).isEqualTo("한경 증권");
		server.verify();
	}

	@Test
	void preservesBearishRiskHeadlinesEvenWhenBullishArticlesAreNewer() {
		Instant now = Instant.parse("2026-12-16T22:45:00Z");
		Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);

		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

		String feed = """
				<?xml version="1.0" encoding="UTF-8"?>
				<rss version="2.0"><channel>
				  <item><title>코스피 상승 출발 기대 1</title><description>강세</description><pubDate>Wed, 16 Dec 2026 22:40:00 GMT</pubDate></item>
				  <item><title>신고가 랠리 지속 전망 2</title><description>호조</description><pubDate>Wed, 16 Dec 2026 22:35:00 GMT</pubDate></item>
				  <item><title>수출 호조세 이어져 3</title><description>성장</description><pubDate>Wed, 16 Dec 2026 22:30:00 GMT</pubDate></item>
				  <item><title>기관 매수 유입 확대 4</title><description>기대</description><pubDate>Wed, 16 Dec 2026 22:25:00 GMT</pubDate></item>
				  <item><title>반도체 실적 하향 우려 및 외국인 순매도 급락 경고</title><description>관세 리스크 부각</description><pubDate>Wed, 16 Dec 2026 19:00:00 GMT</pubDate></item>
				</channel></rss>
				""";

		server.expect(once(), requestTo("https://hk.test/finance"))
				.andRespond(withSuccess(feed, MediaType.APPLICATION_XML));

		MarketNewsRssClient client = new MarketNewsRssClient(
				builder.build(),
				List.of(),
				List.of(new FeedSource("한경 증권", "https://hk.test/finance", 3)),
				fixedClock);

		List<NewsHeadline> kr = client.fetchKrMarketHeadlines(List.of());
		assertThat(kr).hasSize(3);
		assertThat(kr).anyMatch(h -> h.title().contains("급락 경고") && MarketNewsRssClient.isBearishHeadline(h));
		server.verify();
	}

	@Test
	void rejectsXmlWithDoctypeToPreventXxe() {
		String malicious = """
				<?xml version="1.0" encoding="UTF-8"?>
				<!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
				<rss><channel><item><title>&xxe;</title></item></channel></rss>
				""";

		List<NewsHeadline> result = MarketNewsRssClient.parseRssXml(
				"test",
				malicious.getBytes(StandardCharsets.UTF_8),
				Instant.EPOCH);

		assertThat(result).isEmpty();
	}

	@Test
	void fetchesStockSpecificHeadlinesExtractsPublisherAndCleansEtfPrefix() {
		Instant now = Instant.parse("2026-12-17T07:05:00Z");
		Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);

		assertThat(MarketNewsRssClient.buildStockSearchTerm(new StockNewsQuery("360750", "TIGER 미국S&P500", true)))
				.isEqualTo("미국S&P500 주가 when:1d");
		assertThat(MarketNewsRssClient.buildStockSearchTerm(new StockNewsQuery("NVDA", "엔비디아", false)))
				.isEqualTo("NVDA stock when:1d");

		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();

		String krStockXml = """
				<?xml version="1.0" encoding="UTF-8"?>
				<rss version="2.0"><channel>
				  <item>
				    <title>한화에어로스페이스 유럽 방산 수주 확대에 강세 - 조선비즈</title>
				    <link>https://news.google.com/rss/articles/kr1</link>
				    <description>유럽 대형 수주 기대감</description>
				    <pubDate>Thu, 17 Dec 2026 05:00:00 GMT</pubDate>
				    <source url="https://biz.chosun.com">조선비즈</source>
				  </item>
				  <item>
				    <title>한화에어로스페이스 장중 거래대금 상위 기록 - 매일경제</title>
				    <link>https://news.google.com/rss/articles/kr2</link>
				    <description>기관 매수세 유입</description>
				    <pubDate>Thu, 17 Dec 2026 04:00:00 GMT</pubDate>
				    <source url="https://www.mk.co.kr">매일경제</source>
				  </item>
				</channel></rss>
				""";

		String usStockXml = """
				<?xml version="1.0" encoding="UTF-8"?>
				<rss version="2.0"><channel>
				  <item>
				    <title>Nvidia Unveils Next-Gen AI Rack Chip - Reuters</title>
				    <link>https://news.google.com/rss/articles/us1</link>
				    <description>Strong data-center demand continues.</description>
				    <pubDate>Thu, 17 Dec 2026 02:00:00 GMT</pubDate>
				    <source url="https://www.reuters.com">Reuters</source>
				  </item>
				</channel></rss>
				""";

		server.expect(once(), requestTo(startsWith("https://gnews.test/search?q=")))
				.andRespond(withSuccess(krStockXml, MediaType.APPLICATION_XML));
		server.expect(once(), requestTo(startsWith("https://gnews.test/search?q=")))
				.andRespond(withSuccess(usStockXml, MediaType.APPLICATION_XML));

		MarketNewsRssClient client = new MarketNewsRssClient(
				builder.build(), List.of(), List.of(), "https://gnews.test/search", fixedClock);
		try {
			List<NewsHeadline> headlines = client.fetchStockSpecificHeadlines(List.of(
					new StockNewsQuery("012450", "한화에어로스페이스", true),
					new StockNewsQuery("NVDA", "엔비디아", false)), 1, 4);

			assertThat(headlines).hasSize(2);
			assertThat(headlines).anySatisfy(h -> {
				assertThat(h.source()).isEqualTo("조선비즈");
				assertThat(h.title()).isEqualTo("한화에어로스페이스 유럽 방산 수주 확대에 강세");
				assertThat(h.url()).isEqualTo("https://news.google.com/rss/articles/kr1");
			});
			assertThat(headlines).anySatisfy(h -> {
				assertThat(h.source()).isEqualTo("Reuters");
				assertThat(h.title()).isEqualTo("Nvidia Unveils Next-Gen AI Rack Chip");
			});
			server.verify();
		} finally {
			client.shutdown();
		}
	}
}
