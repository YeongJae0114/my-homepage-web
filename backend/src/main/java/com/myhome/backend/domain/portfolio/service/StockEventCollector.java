package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.DartClient;
import com.myhome.backend.domain.portfolio.client.DartClient.DartFiling;
import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.KisClient.KisCorporateEvent;
import com.myhome.backend.domain.portfolio.client.SecClient;
import com.myhome.backend.domain.portfolio.client.SecClient.SecFiling;
import com.myhome.backend.domain.portfolio.client.StockCalendarClient;
import com.myhome.backend.domain.portfolio.client.StockCalendarClient.CompanyEvent;
import com.myhome.backend.domain.portfolio.client.TossInvestClient;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.StockEvent;
import com.myhome.backend.domain.portfolio.entity.StockEvent.Status;
import com.myhome.backend.domain.portfolio.entity.StockEvent.Type;
import com.myhome.backend.domain.portfolio.entity.StockFiling;
import com.myhome.backend.domain.portfolio.entity.StockFiling.Level;
import com.myhome.backend.domain.portfolio.entity.StockFiling.Notice;
import com.myhome.backend.domain.portfolio.entity.StockProfile;
import com.myhome.backend.domain.portfolio.repository.StockEventRepository;
import com.myhome.backend.domain.portfolio.repository.StockFilingRepository;
import com.myhome.backend.domain.portfolio.repository.StockProfileRepository;
import com.myhome.backend.domain.portfolio.service.EarningsDates.NextDate;
import com.myhome.backend.domain.portfolio.service.TrackedStocks.Tracked;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Collects schedules and filings per stock. A source that fails is recorded on the stock's profile, never shown as
 * "nothing found". Not transactional on purpose: no database connection is held while waiting for other sites.
 */
@Slf4j
@Service
public class StockEventCollector {

	static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
	static final String EARNINGS_TITLE = "실적 발표";
	/** The form of every Korean filing; their names say the rest. */
	static final String DART = "DART";
	/** A year of results, and a month for the ones that are late. */
	private static final int DART_HISTORY_DAYS = 394;
	private static final int DART_NOTICE_DAYS = 60;
	private static final Duration FILING_HISTORY = Duration.ofDays(90);
	/** After a long outage, or when a stock is watched again, older filings are stored without a message. */
	private static final Duration NEWS_AGE = Duration.ofDays(7);
	private static final int DAYS_AHEAD = 90;

	private final TrackedStocks trackedStocks;
	private final StockEventRepository eventRepository;
	private final StockFilingRepository filingRepository;
	private final StockProfileRepository profileRepository;
	private final SecClient secClient;
	private final DartClient dartClient;
	private final StockCalendarClient calendarClient;
	private final KisClient kisClient;
	private final TossInvestClient tossClient;
	private final Clock clock;
	private final long callIntervalMillis;

	@Autowired
	public StockEventCollector(TrackedStocks trackedStocks, StockEventRepository eventRepository,
			StockFilingRepository filingRepository, StockProfileRepository profileRepository, SecClient secClient,
			DartClient dartClient, StockCalendarClient calendarClient, KisClient kisClient, TossInvestClient tossClient) {
		this(trackedStocks, eventRepository, filingRepository, profileRepository, secClient, dartClient, calendarClient, kisClient,
				tossClient, Clock.systemUTC(), 350L);
	}

	StockEventCollector(TrackedStocks trackedStocks, StockEventRepository eventRepository,
			StockFilingRepository filingRepository, StockProfileRepository profileRepository, SecClient secClient,
			DartClient dartClient, StockCalendarClient calendarClient, KisClient kisClient, TossInvestClient tossClient, Clock clock,
			long callIntervalMillis) {
		this.trackedStocks = trackedStocks;
		this.eventRepository = eventRepository;
		this.filingRepository = filingRepository;
		this.profileRepository = profileRepository;
		this.secClient = secClient;
		this.dartClient = dartClient;
		this.calendarClient = calendarClient;
		this.kisClient = kisClient;
		this.tossClient = tossClient;
		this.clock = clock;
		this.callIntervalMillis = callIntervalMillis;
	}

	/** Everything again, once a day. */
	public void refreshAll() {
		Collection<Tracked> tracked = trackedStocks.load().values();
		tracked.forEach(this::refreshSafely);
		log.info("Stock schedule refreshed for {} stocks.", tracked.size());
	}

	/** A stock bought or watched since the last look gets its schedule now, not tomorrow. */
	public void refreshNewStocks() {
		Map<Long, Tracked> tracked = trackedStocks.load();
		Set<Long> known = profileRepository.findAllById(tracked.keySet()).stream()
				.filter(profile -> profile.getRefreshedAt() != null)
				.map(StockProfile::getInstrumentId)
				.collect(Collectors.toSet());
		List<Tracked> fresh = tracked.values().stream().filter(stock -> !known.contains(stock.id())).toList();
		if (!fresh.isEmpty()) {
			fresh.forEach(this::refreshSafely);
			refreshSectors(fresh);
		}
	}

	public void refreshSectors() {
		refreshSectors(trackedStocks.load().values());
	}

	private void refreshSectors(Collection<Tracked> stocks) {
		Map<Boolean, List<Tracked>> byDomestic = stocks.stream()
				.filter(stock -> stock.instrument().getInstrumentType() == Instrument.InstrumentType.STOCK)
				.collect(Collectors.partitioningBy(stock -> stock.instrument().getMarket() == Market.KRX));
		byDomestic.forEach((domestic, group) -> {
			try {
				Map<String, List<String>> names = tossClient.fetchSectorNames(
						group.stream().map(stock -> stock.instrument().getSymbol()).collect(Collectors.toSet()),
						domestic ? "KR" : "US");
				for (Tracked stock : group) {
					List<String> sectors = names.get(stock.instrument().getSymbol());
					if (sectors != null) {
						updateProfile(stock.id(), profile -> profile.setSectors(
								clip(sectors.stream().distinct().collect(Collectors.joining(", ")), 500)));
					}
				}
			} catch (RuntimeException exception) {
				log.warn("Toss sectors unavailable: {}", reason(exception));
			}
		});
	}

	/** New SEC filings of every followed US stock. */
	public void pollFilings() {
		poll(Tracked::usStock, this::fetchFilings);
	}

	/** New DART filings of every followed Korean stock. */
	public void pollDomesticFilings() {
		if (dartClient.isConfigured()) {
			poll(Tracked::domesticStock, stock -> {
				if (fetchDomesticFilings(stock).stream().anyMatch(filing -> DartRules.touchesEarnings(filing.getTitle()))) {
					refreshDomesticEarnings(stock);
				}
			});
		}
	}

	private void poll(Predicate<Tracked> which, Consumer<Tracked> fetch) {
		for (Tracked stock : trackedStocks.load().values()) {
			if (which.test(stock)) {
				try {
					fetch.accept(stock);
				} catch (RuntimeException exception) {
					log.warn("Filings failed for {}: {}", stock.instrument().getSymbol(), reason(exception));
				}
				pause();
			}
		}
	}

	private void refreshSafely(Tracked stock) {
		try {
			if (stock.usStock()) {
				refreshEarnings(stock);
			} else if (stock.domesticStock() && dartClient.isConfigured()) {
				// Each records its own failure; one must not stop the other.
				attempt("DART", new ArrayList<>(), () -> fetchDomesticFilings(stock));
				refreshDomesticEarnings(stock);
			}
			refreshCorporateEvents(stock);
			updateProfile(stock.id(), profile -> profile.setRefreshedAt(clock.instant()));
		} catch (RuntimeException exception) {
			log.warn("Stock schedule failed for {}: {}", stock.instrument().getSymbol(), reason(exception));
		}
		pause();
	}

	private void refreshEarnings(Tracked stock) {
		String symbol = stock.instrument().getSymbol();
		LocalDate today = LocalDate.ofInstant(clock.instant(), NEW_YORK);
		List<String> failures = new ArrayList<>();
		List<SecFiling> filings = attempt("SEC", failures, () -> fetchFilings(stock));
		LocalDate alpha = attempt("Alpha Vantage", failures, () -> calendarClient.alphaVantageEarningsDate(symbol));
		List<CompanyEvent> company = attempt("회사 일정", failures, () -> calendarClient.companyEvents(symbol));

		LocalDate announced = null;
		if (company != null) {
			announced = company.stream().filter(event -> event.isEarnings() && !event.date().isBefore(today))
					.map(CompanyEvent::date).min(Comparator.naturalOrder()).orElse(null);
			saveCollected(stock.id(), "IR:", today, company.stream().filter(event -> !event.isEarnings())
					// Without the date in the key, a moved event is noticed instead of listed twice.
					.map(event -> new Collected("IR:" + event.date().getYear() + ":" + event.title(), Type.COMPANY,
							event.title(), event.date(), "회사 공식 일정", event.url())).toList());
		}
		NextDate next = EarningsDates.combine(today, announced,
				filings == null ? null : EarningsDates.estimate(filings), alpha);
		applyEarnings(stock.id(), today, next, !failures.isEmpty());
		// Without a key the calendar is silent, not failing, so only a date from it counts as an answer.
		boolean answered = filings != null || alpha != null;
		updateProfile(stock.id(), profile -> {
			if (answered) {
				profile.setEarningsOkAt(clock.instant());
			}
			profile.setEarningsError(failures.isEmpty() ? null : clip(String.join(", ", failures), 300));
		});
	}

	/** Stores what is new since the last look and returns it. */
	private List<StockFiling> fetchDomesticFilings(Tracked stock) {
		Long id = stock.id();
		StockProfile before = profile(id);
		Instant now = clock.instant();
		LocalDate today = LocalDate.ofInstant(now, SEOUL);
		boolean firstLook = before.getFilingsOkAt() == null;
		try {
			// A few days of overlap: DART gives no time of day, and what is already stored is skipped.
			LocalDate from = firstLook ? today.minusDays(FILING_HISTORY.toDays())
					: LocalDate.ofInstant(before.getFilingsOkAt(), SEOUL).minusDays(3);
			List<StockFiling> fresh = store(id, dartClient.fetchFilings(corpCode(stock), from, null).stream()
					.map(filing -> new Found(filing.receiptNo(), DART, null, new FilingRules.Rule(DartRules.level(filing.name()), filing.name()),
							filing.pageUrl(), filing.filedOn().equals(today) ? now : filing.filedOn().atTime(9, 0).atZone(SEOUL).toInstant()))
					.toList(), firstLook, before.isAlertsEnabled());
			updateProfile(id, profile -> {
				profile.setFilingsOkAt(now);
				profile.setFilingsError(null);
			});
			return fresh;
		} catch (RuntimeException exception) {
			updateProfile(id, profile -> profile.setFilingsError(clip(reason(exception), 300)));
			throw exception;
		}
	}

	/** The company's own notice of the date; else an investor meeting about results; else last year's date plus 52 weeks. */
	private void refreshDomesticEarnings(Tracked stock) {
		Long id = stock.id();
		LocalDate today = LocalDate.ofInstant(clock.instant(), SEOUL);
		try {
			String corpCode = corpCode(stock);
			LocalDate from = today.minusDays(DART_HISTORY_DAYS);
			List<DartFiling> history = new ArrayList<>(dartClient.fetchFilings(corpCode, from, "I"));
			history.addAll(dartClient.fetchFilings(corpCode, from, "A"));
			List<DartFiling> results = DartRules.results(history);
			LocalDate expected = DartRules.estimate(results);

			LocalDate announced = null;
			LocalDate resultsMeeting = null;
			List<Collected> meetings = new ArrayList<>();
			for (DartFiling notice : history) {
				boolean resultsDate = DartRules.isResultsDateNotice(notice.name());
				if (notice.corrected() || notice.filedOn().isBefore(today.minusDays(DART_NOTICE_DAYS))
						|| !(resultsDate || DartRules.isMeetingNotice(notice.name()))) {
					continue;
				}
				String text = dartClient.fetchText(notice.receiptNo());
				LocalDate date = DartRules.plannedDate(notice.name(), text);
				if (date == null || date.isBefore(today)) {
					continue;
				}
				if (resultsDate) {
					announced = earlier(announced, date);
					continue;
				}
				meetings.add(new Collected("DART:" + notice.receiptNo(), Type.COMPANY, "기업설명회 (IR)", date, "회사 공시 (DART)",
						notice.pageUrl()));
				if (DartRules.aboutResults(text) && expected != null
						&& Math.abs(ChronoUnit.DAYS.between(date, expected)) <= EarningsDates.RESULT_WINDOW_DAYS) {
					resultsMeeting = earlier(resultsMeeting, date);
				}
			}
			saveCollected(id, "DART:", today, meetings);
			NextDate next = announced == null && resultsMeeting != null
					? new NextDate(resultsMeeting, null, Status.LIKELY, "기업설명회 공시 (DART)")
					: EarningsDates.combine(today, announced, expected, null);
			StockEvent open = openEarnings(eventRepository.findByInstrumentIdOrderByIdAsc(id));
			if (open != null && open.getDateFrom() != null) {
				results.stream()
						.filter(filing -> !filing.filedOn().isBefore(open.getDateFrom().minusDays(EarningsDates.RESULT_WINDOW_DAYS)))
						.min(Comparator.comparing(DartFiling::filedOn))
						.ifPresent(filing -> complete(open, filing.filedOn(), "DART 공시로 확인", filing.pageUrl()));
			}
			applyEarnings(id, today, next, false);
			updateProfile(id, profile -> {
				profile.setEarningsOkAt(clock.instant());
				profile.setEarningsError(null);
			});
		} catch (RuntimeException exception) {
			updateProfile(id, profile -> profile.setEarningsError(clip(reason(exception), 300)));
		}
	}

	private static LocalDate earlier(LocalDate known, LocalDate date) {
		return known == null || date.isBefore(known) ? date : known;
	}

	private String corpCode(Tracked stock) {
		String known = profile(stock.id()).getCik();
		String corpCode = known != null ? known : dartClient.findCorpCode(stock.instrument().getSymbol());
		if (corpCode == null) {
			throw new IllegalStateException("DART 목록에 없는 종목입니다");
		}
		if (known == null) {
			updateProfile(stock.id(), profile -> profile.setCik(corpCode));
		}
		return corpCode;
	}

	/** Reads the filing list, stores what is new, and closes the earnings entry when the results are in it. */
	private List<SecFiling> fetchFilings(Tracked stock) {
		Long id = stock.id();
		StockProfile before = profile(id);
		try {
			String cik = before.getCik() != null ? before.getCik() : secClient.findCik(stock.instrument().getSymbol());
			if (cik == null) {
				throw new IllegalStateException("SEC 목록에 없는 종목입니다");
			}
			List<SecFiling> filings = secClient.fetchFilings(cik);
			store(id, filings.stream().map(filing -> new Found(filing.accession(), filing.form(), filing.items(),
					FilingRules.classify(filing.form(), filing.items()), secClient.pageUrl(cik, filing), filing.acceptedAt())).toList(),
					before.getFilingsOkAt() == null, before.isAlertsEnabled());
			completeEarnings(id, cik, filings);
			updateProfile(id, profile -> {
				profile.setCik(cik);
				profile.setFilingsOkAt(clock.instant());
				profile.setFilingsError(null);
			});
			return filings;
		} catch (RuntimeException exception) {
			updateProfile(id, profile -> profile.setFilingsError(clip(reason(exception), 300)));
			throw exception;
		}
	}

	private record Found(String accession, String form, String items, FilingRules.Rule rule, String url, Instant filedAt) {
	}

	private List<StockFiling> store(Long id, List<Found> filings, boolean firstLook, boolean alertsEnabled) {
		Instant now = clock.instant();
		Set<String> seen = filingRepository.findAccessions(id);
		List<StockFiling> fresh = new ArrayList<>();
		for (Found filing : filings) {
			if (filing.filedAt().isBefore(now.minus(FILING_HISTORY)) || !seen.add(filing.accession())) {
				continue;
			}
			boolean announce = !firstLook && alertsEnabled && filing.rule().level() != Level.REFERENCE
					&& filing.filedAt().isAfter(now.minus(NEWS_AGE));
			fresh.add(new StockFiling(id, filing.accession(), clip(filing.form(), 20), clip(filing.items(), 200), filing.rule().level(),
					clip(filing.rule().title(), 200), filing.url(), filing.filedAt(), announce ? Notice.PENDING : Notice.NONE));
		}
		return filingRepository.saveAll(fresh);
	}

	private void completeEarnings(Long id, String cik, List<SecFiling> filings) {
		StockEvent open = openEarnings(eventRepository.findByInstrumentIdOrderByIdAsc(id));
		if (open == null || open.getDateFrom() == null) {
			return;
		}
		LocalDate today = LocalDate.ofInstant(clock.instant(), NEW_YORK);
		// A foreign company reports on form 6-K, which says nothing about its content: count one only after the date.
		boolean foreign = filings.stream().noneMatch(EarningsDates::isQuarterlyReport);
		filings.stream()
				.filter(filing -> EarningsDates.isResults(filing) || EarningsDates.isQuarterlyReport(filing)
						? !filing.filedOn().isBefore(open.getDateFrom().minusDays(EarningsDates.RESULT_WINDOW_DAYS))
						: foreign && "6-K".equals(filing.form()) && open.lastDate().isBefore(today)
								&& !filing.filedOn().isBefore(open.getDateFrom()))
				.min(Comparator.comparing(SecFiling::acceptedAt))
				.ifPresent(filing -> complete(open, filing.filedOn(), "SEC 공시로 확인", secClient.pageUrl(cik, filing)));
	}

	private void complete(StockEvent open, LocalDate announcedOn, String source, String url) {
		open.setStatus(Status.DONE);
		open.setDateFrom(announcedOn);
		open.setDateTo(null);
		open.setSource(source);
		open.setSourceUrl(url);
		open.setChangeNote(null);
		save(open);
	}

	private void applyEarnings(Long id, LocalDate today, NextDate next, boolean incomplete) {
		List<StockEvent> events = eventRepository.findByInstrumentIdOrderByIdAsc(id);
		StockEvent open = openEarnings(events);
		if (open == null) {
			LocalDate lastDone = events.stream()
					.filter(event -> event.getEventType() == Type.EARNINGS && event.getDateFrom() != null)
					.map(StockEvent::getDateFrom).max(Comparator.naturalOrder()).orElse(null);
			// Right after the results the sources still show the quarter that just ended.
			if (lastDone != null && (next == null || next.from().isBefore(lastDone.plusDays(45)))) {
				return;
			}
			open = new StockEvent(id, Type.EARNINGS, EARNINGS_TITLE, Status.UNKNOWN, clock.instant());
			if (next != null) {
				open.setDateFrom(next.from());
				open.setDateTo(next.to());
				open.setStatus(next.status());
				open.setSource(next.source());
			}
			save(open);
			return;
		}
		String before = describe(open);
		boolean hadDate = open.getDateFrom() != null;
		// One silent source must not turn a good date into a worse one.
		boolean keep = open.isUserEdited() || next == null || (incomplete && hadDate && next.status() != Status.CONFIRMED);
		if (!keep) {
			boolean moved = !Objects.equals(open.getDateFrom(), next.from()) || !Objects.equals(open.getDateTo(), next.to());
			boolean newlyConfirmed = next.status() == Status.CONFIRMED && open.getStatus() != Status.CONFIRMED;
			open.setDateFrom(next.from());
			open.setDateTo(next.to());
			open.setSource(next.source());
			if (open.getStatus() != Status.OVERDUE || !open.lastDate().isBefore(today)) {
				open.setStatus(next.status());
			}
			if (hadDate && (newlyConfirmed || (moved && next.status() != Status.ESTIMATED))) {
				open.setChangeNote(clip(before + " → " + describe(open), 300));
			}
		}
		if (open.getDateFrom() != null && open.lastDate().isBefore(today) && open.getStatus() != Status.OVERDUE) {
			open.setStatus(Status.OVERDUE);
			open.setChangeNote("예상한 날(%s)이 지났는데 아직 발표가 확인되지 않습니다".formatted(dates(open)));
		}
		save(open);
	}

	private void refreshCorporateEvents(Tracked stock) {
		if (!kisClient.isConfigured() || stock.instrument().getPriceSource() != Instrument.PriceSource.KIS) {
			return;
		}
		boolean domestic = stock.instrument().getMarket() == Market.KRX;
		LocalDate today = LocalDate.ofInstant(clock.instant(), domestic ? SEOUL : NEW_YORK);
		String symbol = stock.instrument().getSymbol();
		try {
			List<KisCorporateEvent> rows = domestic
					? kisClient.fetchDomesticCorporateEvents(symbol, today, today.plusDays(DAYS_AHEAD))
					: kisClient.fetchOverseasCorporateEvents(symbol, today, today.plusDays(DAYS_AHEAD));
			String source = domestic ? "한국투자증권 (예탁결제원)" : "한국투자증권 (해외 권리 정보)";
			saveCollected(stock.id(), "KIS:", today, rows.stream().map(row -> new Collected(
					clip("KIS:" + row.title() + ":" + row.date(), 200),
					row.dividend() ? Type.DIVIDEND : "주주총회".equals(row.title()) ? Type.MEETING : Type.COMPANY,
					row.title() + (row.note() == null || row.note().isBlank() ? "" : " (" + row.note() + ")"),
					row.date(), source, null)).toList());
			updateProfile(stock.id(), profile -> {
				profile.setDividendsOkAt(clock.instant());
				profile.setDividendsError(null);
			});
		} catch (RuntimeException exception) {
			updateProfile(stock.id(), profile -> profile.setDividendsError(clip(reason(exception), 300)));
		}
	}

	private record Collected(String key, Type type, String title, LocalDate date, String source, String url) {
	}

	private void saveCollected(Long id, String prefix, LocalDate today, List<Collected> found) {
		List<StockEvent> existing = eventRepository.findByInstrumentIdOrderByIdAsc(id).stream()
				.filter(event -> event.getAutoKey() != null && event.getAutoKey().startsWith(prefix)).toList();
		Set<String> keys = new HashSet<>();
		for (Collected item : found) {
			String key = clip(item.key(), 200);
			if (item.date().isBefore(today) || !keys.add(key)) {
				continue;
			}
			StockEvent event = existing.stream().filter(old -> key.equals(old.getAutoKey())).findFirst().orElse(null);
			if (event == null) {
				event = new StockEvent(id, item.type(), item.title(), Status.CONFIRMED, clock.instant());
				event.setAutoKey(key);
			} else if (event.isUserEdited() || item.date().equals(event.getDateFrom())) {
				continue;
			} else {
				event.setChangeNote("날짜 변경: %s → %s".formatted(day(event.getDateFrom()), day(item.date())));
			}
			event.setDateFrom(item.date());
			event.setSource(item.source());
			event.setSourceUrl(item.url() == null || item.url().length() > 500 ? null : item.url());
			save(event);
		}
		// Called off or moved to another key. An empty answer proves nothing, so it removes nothing.
		if (!found.isEmpty()) {
			eventRepository.deleteAll(existing.stream()
					.filter(old -> !old.isUserEdited() && !keys.contains(old.getAutoKey())
							&& old.getDateFrom() != null && !old.getDateFrom().isBefore(today))
					.toList());
		}
	}

	private static StockEvent openEarnings(List<StockEvent> events) {
		return events.stream()
				.filter(event -> event.getEventType() == Type.EARNINGS && event.getStatus() != Status.DONE)
				.findFirst().orElse(null);
	}

	private void save(StockEvent event) {
		event.setUpdatedAt(clock.instant());
		eventRepository.save(event);
	}

	private StockProfile profile(Long id) {
		return profileRepository.findById(id).orElseGet(() -> profileRepository.save(new StockProfile(id, clock.instant())));
	}

	/** Reads the row again just before writing, so a setting the owner changed meanwhile survives. */
	private void updateProfile(Long id, Consumer<StockProfile> change) {
		StockProfile profile = profile(id);
		change.accept(profile);
		profileRepository.save(profile);
	}

	private static <T> T attempt(String source, List<String> failures, Supplier<T> call) {
		try {
			return call.get();
		} catch (RuntimeException exception) {
			failures.add(source + ": " + reason(exception));
			return null;
		}
	}

	/** Safe to store and show: never the address that was called. */
	static String reason(RuntimeException exception) {
		if (exception instanceof RestClientResponseException response) {
			return "HTTP " + response.getStatusCode().value();
		}
		if (exception instanceof ResourceAccessException) {
			return "연결 실패";
		}
		return exception instanceof IllegalStateException && exception.getMessage() != null
				? exception.getMessage() : "응답을 읽지 못했습니다 (" + exception.getClass().getSimpleName() + ")";
	}

	static String describe(StockEvent event) {
		return switch (event.getStatus()) {
			case CONFIRMED -> "확정 " + dates(event);
			case LIKELY -> "유력 " + dates(event);
			case ESTIMATED -> "예상 " + dates(event);
			case UNKNOWN -> "날짜 모름";
			case OVERDUE -> "발표 대기 " + dates(event);
			case DONE -> "완료 " + dates(event);
		};
	}

	static String dates(StockEvent event) {
		return event.getDateFrom() == null ? "날짜 없음"
				: event.getDateTo() == null || event.getDateTo().equals(event.getDateFrom()) ? day(event.getDateFrom())
						: day(event.getDateFrom()) + "~" + day(event.getDateTo());
	}

	private static String day(LocalDate date) {
		return date.getMonthValue() + "/" + date.getDayOfMonth();
	}

	private static String clip(String text, int max) {
		return text == null || text.length() <= max ? text : text.substring(0, max - 1) + "…";
	}

	private void pause() {
		try {
			Thread.sleep(callIntervalMillis);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("중단되었습니다", exception);
		}
	}
}
