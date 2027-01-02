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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;

import com.myhome.backend.domain.portfolio.client.DartClient;
import com.myhome.backend.domain.portfolio.client.DartClient.DartFiling;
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
import java.util.Map;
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
	private final DartClient dart = mock(DartClient.class);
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
		collector = new StockEventCollector(trackedStocks, events, filings, profiles, sec, dart, calendar,
				mock(KisClient.class), mock(TossInvestClient.class), clock, 0);
		notifier = new StockEventNotifier(trackedStocks, events, filings, profiles, logs, discord, sec, dart, gemini, news,
				mock(DashboardService.class), clock);
	}

	private boolean quiet() {
		return now.atZone(ZoneId.of("Asia/Seoul")).getHour() < 7;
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
			assertThat(field.name()).isEqualTo("바뀐 일정");
			assertThat(field.value()).contains("예상 2/17~3/3 → 확정 2/24");
		});
		assertThat(sent.get(0).fields()).anySatisfy(field -> {
			assertThat(field.name()).isEqualTo("내일");
			assertThat(field.value()).contains("Investor and Financial Analyst Q&A");
		});
		assertThat(sent.get(0).fields()).as("nearest first").extracting(field -> field.name()).containsExactly("내일", "바뀐 일정");

		// 21:00 in Seoul on 5 and 6 January.
		now = Instant.parse("2027-01-05T12:00:00Z");
		notifier.sendTonight();
		assertThat(sent).as("nothing on that night").hasSize(1);
		now = Instant.parse("2027-01-06T12:00:00Z");
		notifier.sendTonight();
		assertThat(sent).hasSize(2);
		assertThat(sent.get(1).title()).isEqualTo("🌙 오늘 밤 미국 일정 (1/6)");
		assertThat(sent.get(1).fields().get(0).value()).contains("**엔비디아** · Investor and Financial Analyst Q&A").doesNotContain("4th Quarter");
		remember(sent.get(1).title());
		notifier.sendTonight();
		assertThat(sent).as("once a night").hasSize(2);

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
	void showsPastedChecklistsWithOneMarkOnly() {
		StockEvent event = mock(StockEvent.class);
		when(event.getChecklist()).thenReturn("☐ 이익률 71%\n✅ - 매출\n-5% 이하면 확인\n[x] 끝난 일");
		assertThat(StockEventNotifier.checklist(event)).isEqualTo("\n　• 이익률 71%\n　• 매출\n　• -5% 이하면 확인");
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
		assertThat(sent.get(0).fields().get(0).name()).startsWith("날짜를 못 찾았습니다");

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
		assertThat(sent.get(0).fields().get(0).value()).contains("**엔비디아** · 공시 (HTTP 403)");
	}

	/** Names and notice text as DART writes them. */
	@Test
	void followsAKoreanStockThroughDart() {
		Instrument company = instruments.save(Instrument.builder().symbol("009150").name("삼성전기").market(Instrument.Market.KRX)
				.tradingCurrency("KRW").instrumentType(Instrument.InstrumentType.STOCK)
				.underlyingAssetClass(Instrument.AssetClass.EQUITY).exposureRegion(Instrument.Region.KR)
				.taxType(Instrument.TaxType.DOMESTIC_STOCK).priceSource(Instrument.PriceSource.KIS).active(true).watched(true).build());
		String results = "연결재무제표기준영업(잠정)실적(공정공시)";
		List<DartFiling> notices = new ArrayList<>(List.of(dartFiling("1", results, "2026-01-23"), dartFiling("2", results, "2026-04-30"),
				dartFiling("3", "[기재정정]" + results, "2026-05-04"), dartFiling("4", results, "2026-07-29"), dartFiling("5", results, "2026-10-28")));
		when(dart.isConfigured()).thenReturn(true);
		when(dart.findCorpCode("009150")).thenReturn("00126371");
		when(dart.fetchFilings(anyString(), any(), isNull())).thenAnswer(call -> List.copyOf(notices));
		when(dart.fetchFilings(anyString(), any(), eq("I"))).thenAnswer(call -> List.copyOf(notices));
		when(dart.fetchText("6")).thenReturn("결산실적공시 예고(안내공시) 2. 결산대상기간 시작일 2026-01-01 종료일 2026-12-31 3. 결산실적 공시예정일 2027-01-26");
		when(dart.fetchText("7")).thenReturn("1. 일시 및 장소 일시 2027-01-13 13:30 3. IR 목적 투자자 이해 증진 6. 주요 내용 경영실적");
		collector.refreshNewStocks();
		assertThat(earnings(company)).returns(Status.ESTIMATED, StockEvent::getStatus);
		assertThat(StockEventCollector.dates(earnings(company))).isEqualTo("1/15~1/29");
		notifier.sendFilings();
		assertThat(sent).as("history is stored without messages").isEmpty();

		now = Instant.parse("2027-01-07T06:00:00Z");
		notices.add(dartFiling("10", "기업설명회(IR)개최(안내공시)", "2027-01-07"));
		when(dart.fetchText("10")).thenReturn("1. 일시 및 장소 일시 2027-01-27 13:30 3. IR 목적 2026년 4분기 경영실적 설명");
		collector.pollDomesticFilings();
		assertThat(earnings(company)).returns(Status.LIKELY, StockEvent::getStatus).returns(LocalDate.parse("2027-01-27"), StockEvent::getDateFrom);

		now = Instant.parse("2027-01-08T06:00:00Z");
		notices.add(dartFiling("6", "결산실적공시예고(안내공시)", "2027-01-08"));
		notices.add(dartFiling("7", "기업설명회(IR)개최(안내공시)", "2027-01-08"));
		notices.add(dartFiling("8", "횡령ㆍ배임혐의발생", "2027-01-08"));
		collector.pollDomesticFilings();
		assertThat(earnings(company)).returns(Status.CONFIRMED, StockEvent::getStatus).returns(LocalDate.parse("2027-01-26"), StockEvent::getDateFrom);
		assertThat(events.findByInstrumentIdOrderByIdAsc(company.getId()))
				.anyMatch(event -> event.getTitle().startsWith("기업설명회") && LocalDate.parse("2027-01-13").equals(event.getDateFrom()));
		when(dart.fetchText("8")).thenReturn("원문");
		notifier.sendFilings();
		assertThat(sent).as("the date notices go into the morning digest").hasSize(1);
		assertThat(sent.get(0).title()).isEqualTo("🚨 삼성전기 · 횡령ㆍ배임혐의발생");
		assertThat(sent.get(0).fields().get(0).value()).contains("쉬운 요약", "rcpNo=8");

		now = Instant.parse("2027-01-26T06:00:00Z");
		notices.add(dartFiling("9", results, "2027-01-26"));
		collector.pollDomesticFilings();
		assertThat(events.findByInstrumentIdOrderByIdAsc(company.getId()).stream().filter(event -> event.getEventType() == Type.EARNINGS))
				.singleElement().returns(Status.DONE, StockEvent::getStatus);

		doThrow(new IllegalStateException("DART: 등록되지 않은 키입니다.")).when(dart).fetchFilings(anyString(), any(), isNull());
		collector.pollDomesticFilings();
		assertThat(profiles.findById(company.getId()).orElseThrow().getFilingsError()).isEqualTo("DART: 등록되지 않은 키입니다.");
	}

	@Test
	void reportsAVeryLargeMoveOfAHeldStockAtAnyHourOncePerTradingDay() {
		TrackedStocks held = mock(TrackedStocks.class);
		when(held.load()).thenReturn(Map.of(nvidia.getId(), new TrackedStocks.Tracked(nvidia, BigDecimal.TEN)));
		Clock clock = mock(Clock.class);
		when(clock.instant()).thenAnswer(call -> now);
		StockEventNotifier owner = new StockEventNotifier(held, events, filings, profiles, logs, discord, sec, dart, gemini, news,
				mock(DashboardService.class), clock);
		// 03:00 in Seoul.
		now = Instant.parse("2026-12-29T18:00:00Z");
		owner.checkSharpMoves(List.of(new QuotedInstrument(nvidia, new BigDecimal("130"), new BigDecimal("-9.99"))));
		assertThat(sent).isEmpty();
		List<QuotedInstrument> crash = List.of(new QuotedInstrument(nvidia, new BigDecimal("120.50"), new BigDecimal("-10.4")));
		notifier.checkSharpMoves(crash);
		assertThat(sent).as("only watched").isEmpty();
		owner.checkSharpMoves(crash);
		assertThat(sent).hasSize(1);
		assertThat(sent.get(0).title()).isEqualTo("🚨 엔비디아 하루 10% 이상 하락 (미국 12/29)");
		assertThat(sent.get(0).fields().get(0).value()).contains("-10.40%", "120.5 USD");
		remember(sent.get(0).title());

		// 20:00: the owner refreshes the prices while the market is closed. 23:32: the market has just opened.
		for (String time : new String[] {"2026-12-30T11:00:00Z", "2026-12-30T14:32:00Z"}) {
			now = Instant.parse(time);
			owner.checkSharpMoves(crash);
		}
		assertThat(sent).as("still the move of 29 December").hasSize(1);
		now = Instant.parse("2026-12-30T14:35:00Z");
		owner.checkSharpMoves(crash);
		assertThat(sent).as("in the evening, a new trading day").hasSize(2);
		assertThat(sent.get(1).title()).endsWith("(미국 12/30)");
	}

	/** What the real sender writes down after a delivery. */
	private void remember(String title) {
		logs.save(NotificationLog.builder().channel(NotificationLog.Channel.DISCORD).eventType(NotificationLog.EventType.STOCK_SCHEDULE)
				.title(title).status(DeliveryStatus.SENT).sentAt(now).build());
	}

	private static DartFiling dartFiling(String receiptNo, String name, String date) {
		return new DartFiling(receiptNo, name, LocalDate.parse(date), false);
	}

	private StockEvent earnings(Instrument stock) {
		return events.findByInstrumentIdOrderByIdAsc(stock.getId()).stream()
				.filter(event -> event.getEventType() == Type.EARNINGS).findFirst().orElseThrow();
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
