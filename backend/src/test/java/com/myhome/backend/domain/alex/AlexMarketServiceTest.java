package com.myhome.backend.domain.alex;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.myhome.backend.domain.alex.AlexMarketService.QuoteResponse;
import com.myhome.backend.domain.alex.AlexMarketService.Session;
import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.KisClient.KisQuote;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

class AlexMarketServiceTest {

	private static final Instant START = Instant.parse("2026-12-23T01:00:00Z");

	private final KisClient kis = mock(KisClient.class);
	private final Clock clock = mock(Clock.class);

	@Test
	void keepsTheLastRealPriceAndItsTimeWhenReadingFails() {
		when(kis.isConfigured()).thenReturn(true);
		when(kis.fetchDomesticIndex("0001")).thenReturn(quote("4120.35", "0.80")).thenThrow(new IllegalStateException("down"));
		when(kis.fetchOverseasIndex("COMP")).thenThrow(new IllegalStateException("down"));
		when(kis.fetchWonPerDollar()).thenReturn(quote("1452.30", "-0.30"));
		when(kis.fetchOverseasQuote(Market.NASDAQ, "NVDA")).thenReturn(quote("184.20", "3.20"));
		when(clock.instant()).thenReturn(START);
		AlexMarketService service = new AlexMarketService(kis, clock);

		assertThat(service.market().quotes()).extracting(QuoteResponse::price)
				.containsExactly(new BigDecimal("4120.35"), null, new BigDecimal("1452.30"), new BigDecimal("184.20"));

		when(clock.instant()).thenReturn(START.plusSeconds(60));
		service.market();
		verify(kis, times(1)).fetchDomesticIndex("0001");

		Instant later = START.plusSeconds(300);
		when(clock.instant()).thenReturn(later);
		assertThat(service.market().quotes()).extracting(QuoteResponse::asOf).containsExactly(START, null, later, later);
		assertThat(service.market().quotes().get(0).price()).isEqualByComparingTo("4120.35");
	}

	@Test
	void namesTheSession() {
		assertThat(sessionAt("2026-12-23T10:00")).isEqualTo(Session.KR_OPEN);
		assertThat(sessionAt("2026-12-23T15:30")).isEqualTo(Session.CLOSED);
		// Winter: New York trades from 23:30 to 06:00 in Seoul. Summer: from 22:30 to 05:00.
		assertThat(sessionAt("2026-12-23T23:30")).isEqualTo(Session.US_OPEN);
		assertThat(sessionAt("2026-12-24T05:59")).isEqualTo(Session.US_OPEN);
		assertThat(sessionAt("2026-12-24T06:00")).isEqualTo(Session.CLOSED);
		assertThat(sessionAt("2026-07-15T22:30")).isEqualTo(Session.US_OPEN);
		assertThat(sessionAt("2026-12-25T10:00")).isEqualTo(Session.HOLIDAY);
		assertThat(sessionAt("2026-12-27T10:00")).isEqualTo(Session.CLOSED);
	}

	private static Session sessionAt(String seoul) {
		return AlexMarketService.session(ZonedDateTime.parse(seoul + ":00+09:00[Asia/Seoul]"));
	}

	private static KisQuote quote(String price, String change) {
		return new KisQuote(new BigDecimal(price), new BigDecimal(change));
	}
}
