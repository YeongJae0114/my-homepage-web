package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.AiReportDtos.OpinionResult;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.StructuredReportContent;
import com.myhome.backend.domain.portfolio.entity.AiReport;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportStatus;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.repository.AiReportRepository;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.PriceRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks what prices did one and four weeks after the coach's opinions of the last 13 weeks.
 * ponytail: raw price moves, no market comparison or split adjustment. In a rising market positive opinions look better than they are.
 */
@Component
@RequiredArgsConstructor
class OpinionReviewer {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final int LOOKBACK_DAYS = 91;
	private static final Set<String> POSITIVE = Set.of("매수검토", "긍정", "양호");
	private static final Set<String> NEGATIVE = Set.of("주의");

	private final AiReportRepository reportRepository;
	private final InstrumentRepository instrumentRepository;
	private final PriceRepository priceRepository;

	private record Opinion(String symbol, boolean positive, LocalDate date, ReportType reportType) {
	}

	List<OpinionResult> review(LocalDate today) {
		List<Opinion> opinions = opinionsSince(today.minusDays(LOOKBACK_DAYS));
		if (opinions.isEmpty()) {
			return List.of();
		}
		Map<String, Instrument> instruments = new HashMap<>();
		instrumentRepository.findAllByOrderByNameAsc().forEach(item -> instruments.putIfAbsent(item.getSymbol(), item));
		Map<Long, TreeMap<LocalDate, BigDecimal>> prices = new HashMap<>();
		priceRepository.findByInstrumentIdInAndPriceDateGreaterThanEqualOrderByInstrumentIdAscPriceDateDesc(
						instruments.values().stream().map(Instrument::getId).toList(), today.minusDays(LOOKBACK_DAYS + 14))
				.forEach(price -> prices.computeIfAbsent(price.getInstrumentId(), id -> new TreeMap<>())
						.put(price.getPriceDate(), price.getClosePrice()));

		List<OpinionResult> results = new ArrayList<>();
		for (int weeks : List.of(1, 4)) {
			for (boolean positive : List.of(true, false)) {
				List<BigDecimal> changes = new ArrayList<>();
				for (Opinion opinion : opinions) {
					Instrument instrument = instruments.get(opinion.symbol());
					if (opinion.positive() == positive && instrument != null && prices.containsKey(instrument.getId())) {
						BigDecimal change = changeAfter(prices.get(instrument.getId()), knownPriceDate(opinion, instrument), weeks, today);
						if (change != null) {
							changes.add(change);
						}
					}
				}
				if (!changes.isEmpty()) {
					int matched = (int) changes.stream().filter(change -> change.signum() == (positive ? 1 : -1)).count();
					results.add(new OpinionResult(positive, weeks, changes.size(), matched,
							changes.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
									.divide(BigDecimal.valueOf(changes.size()), 2, RoundingMode.HALF_UP)));
				}
			}
		}
		return results;
	}

	/** The same view on the same stock counts once a week, or a stock held for months would drown out the rest. */
	private List<Opinion> opinionsSince(LocalDate from) {
		List<Opinion> opinions = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		for (AiReport report : reportRepository.findByStatusAndReportDateGreaterThanEqualOrderByCreatedAtAsc(ReportStatus.READY, from)) {
			if (!StringUtils.hasText(report.getContentJson())) {
				continue;
			}
			StructuredReportContent content = JSON.readValue(report.getContentJson(), StructuredReportContent.class);
			Map<String, String> stances = new HashMap<>();
			if (content.holdingAnalyses() != null) {
				content.holdingAnalyses().forEach(item -> stances.put(item.symbol(), item.stance()));
			}
			if (content.watchlistSignals() != null) {
				content.watchlistSignals().forEach(item -> stances.put(item.symbol(), item.stance()));
			}
			LocalDate week = report.getReportDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
			stances.forEach((symbol, stance) -> {
				String view = stance == null ? "" : stance.replace(" ", "");
				if ((POSITIVE.contains(view) || NEGATIVE.contains(view)) && seen.add(symbol + POSITIVE.contains(view) + week)) {
					opinions.add(new Opinion(symbol, POSITIVE.contains(view), report.getReportDate(), report.getReportType()));
				}
			});
		}
		return opinions;
	}

	/** Only the 16:05 brief knew that day's Korean close. Everything else was written from the day before. */
	private static LocalDate knownPriceDate(Opinion opinion, Instrument instrument) {
		return opinion.reportType() == ReportType.DAILY_BRIEF && instrument.getMarket() == Market.KRX
				? opinion.date()
				: opinion.date().minusDays(1);
	}

	static BigDecimal changeAfter(TreeMap<LocalDate, BigDecimal> prices, LocalDate knownDate, int weeks, LocalDate today) {
		LocalDate target = knownDate.plusWeeks(weeks);
		Map.Entry<LocalDate, BigDecimal> base = prices.floorEntry(knownDate);
		Map.Entry<LocalDate, BigDecimal> end = prices.floorEntry(target);
		// Long gaps mean missing data, not a holiday: comparing across them would mislead.
		if (!target.isBefore(today) || base == null || base.getKey().isBefore(knownDate.minusDays(10))
				|| end.getKey().isBefore(target.minusDays(5)) || !end.getKey().isAfter(base.getKey()) || base.getValue().signum() <= 0) {
			return null;
		}
		return changePct(base.getValue(), end.getValue());
	}

	static BigDecimal changePct(BigDecimal from, BigDecimal to) {
		return to.subtract(from).multiply(BigDecimal.valueOf(100)).divide(from, 2, RoundingMode.HALF_UP);
	}
}
