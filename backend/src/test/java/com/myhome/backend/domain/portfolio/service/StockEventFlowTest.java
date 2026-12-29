package com.myhome.backend.domain.portfolio.service;

import static com.myhome.backend.domain.portfolio.service.EarningsDatesTest.filing;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient;
import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient;
import com.myhome.backend.domain.portfolio.client.SecClient;
import com.myhome.backend.domain.portfolio.client.SecClient.SecFiling;
import com.myhome.backend.domain.portfolio.client.StockCalendarClient;
import com.myhome.backend.domain.portfolio.client.StockCalendarClient.CompanyEvent;
import com.myhome.backend.domain.portfolio.client.TossInvestClient;
import com.myhome.backend.domain.portfolio.dto.StockEventDtos.EventInput;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.NotificationLog;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.DeliveryStatus;
import com.myhome.backend.domain.portfolio.entity.StockEvent;
import com.myhome.backend.domain.portfolio.entity.StockEvent.Status;
import com.myhome.backend.domain.portfolio.entity.StockEvent.Type;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.NotificationLogRepository;
import com.myhome.backend.domain.portfolio.repository.StockEventRepository;
import com.myhome.backend.domain.portfolio.repository.StockFilingRepository;
import com.myhome.backend.domain.portfolio.repository.StockProfileRepository;
import com.myhome.backend.domain.portfolio.service.AlertService.QuotedInstrument;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/** Real tables, fake outside world, and a clock that the test moves. */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url="
		+ "jdbc:h2:mem:portfolio_stock_event_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
class StockEventFlowTest {

	@Autowired private TrackedStocks trackedStocks;
	@Autowired private InstrumentRepository instruments;
	@Autowired private StockEventRepository events;
	@Autowired private StockFilingRepository filings;
	@Autowired private StockProfileRepository profiles;
	@Autowired private NotificationLogRepository logs;
	@Autowired private StockEventService service;

	private final SecClient sec = mock(SecClient.class);
	private final StockCalendarClient calendar = mock(StockCalendarClient.class);
	private final GeminiReportClient gemini = mock(GeminiReportClient.class);
	private final MarketNewsRssClient news = mock(MarketNewsRssClient.class);
	private final DiscordNotificationSender discord = mock(DiscordNotificationSender.class);
	private final List<DiscordEmbedMessage> sent = new ArrayList<>();
	private final List<SecFiling> secFilings = new ArrayList<>();
	private Instant now = Instant.parse("2026-12-28T21:30:00Z");
	private boolean discordDown;
	private StockEventCollector collector;
	private StockEventNotifier notifier;
	private Instrument nvidia;

	@BeforeEach
	void setUp() {
		instruments.deleteAll();
		logs.deleteAll();
		nvidia = instruments.save(Instrument.builder().symbol("NVDA").name("엔비디아").market(Instrument.Market.NASDAQ)
				.tradingCurrency("USD").instrumentType(Instrument.InstrumentType.STOCK)
				.underlyingAssetClass(Instrument.AssetClass.EQUITY).exposureRegion(Instrument.Region.US)
				.taxType(Instrument.TaxType.FOREIGN_STOCK).priceSource(Instrument.PriceSource.KIS).active(true).watched(true).build());
		Clock clock = new Clock() {
			@Override public ZoneId getZone() { return ZoneOffset.UTC; }
			@Override public Clock withZone(ZoneId zone) { return this; }
			@Override public Instant instant() { return now; }
		};
		secFilings.addAll(List.of(
				filing("8-K", "2.02,9.01", "2026-02-25", null), filing("10-K", "", "2026-02-26", "2026-01-25"),
				filing("8-K", "2.02,9.01", "2026-11-17", null), filing("10-Q", "", "2026-12-15", "2026-10-25")));
		when(sec.findCik("NVDA")).thenReturn("0001045810");
		when(sec.fetchFilings("0001045810")).thenAnswer(call -> List.copyOf(secFilings));
		when(sec.pageUrl(anyString(), any())).thenReturn("https://www.sec.gov/filing");
		when(sec.fetchText(anyString(), anyString())).thenReturn("text");
		when(gemini.writeForEvents(anyString(), anyString(), anyBoolean())).thenReturn("{\"summary\":\"쉬운 요약\",\"check\":\"금액\"}");
		when(discord.isConfigured()).thenReturn(true);
		when(discord.isQuietNow()).thenAnswer(call -> quiet());
		when(discord.send(any(), anyBoolean())).thenAnswer(call -> {
			boolean delivered = !discordDown && (call.getArgument(1, Boolean.class) || !quiet());
			if (delivered) {
				sent.add(call.getArgument(0));
			}
			return NotificationLog.builder().status(delivered ? DeliveryStatus.SENT : DeliveryStatus.FAILED).build();
		});
		collector = new StockEventCollector(trackedStocks, events, filings, profiles, sec, calendar,
				mock(KisClient.class), mock(TossInvestClient.class), clock, 0);
		notifier = new StockEventNotifier(trackedStocks, events, filings, profiles, logs, discord, sec, gemini, news,
				mock(DashboardService.class), clock);
	}

	private boolean quiet() {
		int hour = now.atZone(ZoneId.of("Asia/Seoul")).getHour();
		return hour >= 22 || hour < 7;
	}

	private StockEvent earnings() {
		return events.findByInstrumentIdOrderByIdAsc(nvidia.getId()).stream()
				.filter(event -> event.getEventType() == Type.EARNINGS).reduce((first, last) -> last).orElseThrow();
	}

	@Test
	void announcesOnlyNewFilingsOnceAndHoldsTheOrdinaryOnesOvernight() {
		collector.refreshNewStocks();
		notifier.sendFilings();
		assertThat(filings.findAll()).isNotEmpty();
		assertThat(sent).as("filings from before the first look").isEmpty();

		// 03:05 in Seoul: a routine filing waits, a restatement does not.
		now = Instant.parse("2026-12-29T18:05:00Z");
		secFilings.add(new SecFiling("a-1", "8-K", "5.02", now.minusSeconds(300), null, "d.htm"));
		secFilings.add(new SecFiling("a-2", "8-K", "4.02", now.minusSeconds(200), null, "d.htm"));
		secFilings.add(new SecFiling("a-3", "4", "", now.minusSeconds(100), null, "d.htm"));
		collector.pollFilings();
		notifier.sendFilings();
		assertThat(sent).hasSize(1);
		assertThat(sent.get(0).title()).startsWith("🚨 엔비디아 · 과거 재무제표");

		now = Instant.parse("2026-12-29T22:05:00Z");
		discordDown = true;
		notifier.sendFilings();
		discordDown = false;
		notifier.sendFilings();
		notifier.sendFilings();
		assertThat(sent).hasSize(2);
		assertThat(sent.get(1).title()).isEqualTo("📄 엔비디아 새 공시 · 임원·이사 변경");
		assertThat(sent.get(1).fields().get(0).value()).contains("쉬운 요약", "확인할 것: 금액", "https://www.sec.gov/filing");
	}

	@Test
	void sendsTheTitleAndLinkWhenTheSummaryFails() {
		collector.refreshNewStocks();
		now = Instant.parse("2026-12-29T03:05:00Z");
		when(gemini.writeForEvents(anyString(), anyString(), anyBoolean())).thenThrow(new IllegalStateException("한도"));
		secFilings.add(new SecFiling("b-1", "8-K", "4.01", now.minusSeconds(60), null, "d.htm"));
		collector.pollFilings();
		notifier.sendFilings();
		assertThat(sent).hasSize(1);
		assertThat(sent.get(0).fields().get(0).value()).contains("요약을 만들지 못했습니다", "원문 보기");
	}

	@Test
	void followsAnEarningsDateFromEstimateToResult() {
		collector.refreshNewStocks();
		assertThat(earnings().getStatus()).isEqualTo(Status.ESTIMATED);
		assertThat(StockEventCollector.dates(earnings())).isEqualTo("2/17~3/3");

		when(calendar.companyEvents("NVDA")).thenReturn(List.of(
				new CompanyEvent(LocalDate.parse("2027-02-24"), "NVIDIA 4th Quarter FY27 Financial Results", null),
				new CompanyEvent(LocalDate.parse("2027-01-06"), "Investor and Financial Analyst Q&A", null)));
		now = Instant.parse("2027-01-04T21:30:00Z");
		collector.refreshAll();
		now = Instant.parse("2027-01-04T22:30:00Z");
		notifier.sendDigest();
		notifier.sendDigest();
		assertThat(sent).as("one digest a day").hasSize(1);
		assertThat(sent.get(0).fields()).anySatisfy(field -> {
			assertThat(field.name()).isEqualTo("🔄 바뀐 일정");
			assertThat(field.value()).contains("예상 2/17~3/3 → 확정 2/24");
		});
		assertThat(sent.get(0).fields()).anySatisfy(field -> {
			assertThat(field.name()).isEqualTo("📅 내일");
			assertThat(field.value()).contains("Investor and Financial Analyst Q&A");
		});

		// A source that is down for a day must not turn the confirmed date back into an estimate.
		doThrow(new IllegalStateException("회사 일정 중단")).when(calendar).companyEvents("NVDA");
		collector.refreshAll();
		assertThat(earnings().getStatus()).isEqualTo(Status.CONFIRMED);

		now = Instant.parse("2027-02-26T21:30:00Z");
		collector.refreshAll();
		assertThat(earnings().getStatus()).isEqualTo(Status.OVERDUE);

		secFilings.add(filing("8-K", "2.02,9.01", "2027-02-26", null));
		collector.pollFilings();
		assertThat(earnings().getStatus()).isEqualTo(Status.DONE);
		assertThat(earnings().getDateFrom()).isEqualTo("2027-02-26");
		long count = events.count();
		when(calendar.alphaVantageEarningsDate("NVDA")).thenReturn(LocalDate.parse("2027-02-27"));
		collector.refreshAll();
		assertThat(events.count()).as("the quarter just reported is not listed again").isEqualTo(count);
	}

	@Test
	void keepsWhatTheOwnerTypedAndAsksWhenNoDateIsFound() {
		secFilings.clear();
		secFilings.add(filing("4", "", "2026-12-20", null));
		collector.refreshNewStocks();
		assertThat(earnings().getStatus()).isEqualTo(Status.UNKNOWN);
		now = Instant.parse("2027-01-06T22:30:00Z");
		notifier.sendDigest();
		now = Instant.parse("2027-01-07T22:30:00Z");
		notifier.sendDigest();
		assertThat(sent).as("asked once").hasSize(1);
		assertThat(sent.get(0).fields().get(0).name()).startsWith("❓");

		service.updateEvent(earnings().getId(), new EventInput("실적 발표", LocalDate.parse("2027-02-24"), null, true, "이익률 71%", false, false));
		when(calendar.alphaVantageEarningsDate("NVDA")).thenReturn(LocalDate.parse("2027-03-02"));
		collector.refreshAll();
		assertThat(earnings()).returns(LocalDate.parse("2027-02-24"), StockEvent::getDateFrom).returns("이익률 71%", StockEvent::getChecklist);
	}

	@Test
	void reportsASourceThatIsDownForADay() {
		collector.refreshNewStocks();
		doThrow(new IllegalStateException("HTTP 403")).when(sec).fetchFilings(anyString());
		collector.pollFilings();
		now = Instant.parse("2026-12-29T01:00:00Z");
		notifier.sendDigest();
		assertThat(sent).isEmpty();
		now = Instant.parse("2026-12-30T22:30:00Z");
		notifier.sendDigest();
		assertThat(sent).hasSize(1);
		assertThat(sent.get(0).fields().get(0).value()).contains("엔비디아 · 공시 (HTTP 403)");
	}

	@Test
	void reportsASharpMoveOnlyWhenNothingExplainsIt() {
		collector.refreshNewStocks();
		when(news.fetchStockSpecificHeadlines(any(), anyInt(), anyInt())).thenReturn(List.of());
		List<QuotedInstrument> quotes = List.of(new QuotedInstrument(nvidia, new BigDecimal("130"), new BigDecimal("-7.2")));
		now = Instant.parse("2026-12-29T16:00:00Z");
		notifier.checkSharpMoves(quotes);
		notifier.checkSharpMoves(quotes);
		assertThat(logs.findAll()).as("held once for the morning").hasSize(1);
		assertThat(logs.findAll().get(0).getErrorMessage()).isEqualTo(AlertServiceImpl.HELD_NOTE);

		now = Instant.parse("2026-12-30T16:00:00Z");
		secFilings.add(new SecFiling("c-1", "8-K", "8.01", now.minusSeconds(600), null, "d.htm"));
		collector.pollFilings();
		notifier.checkSharpMoves(quotes);
		assertThat(logs.findAll()).hasSize(1);
	}
}
