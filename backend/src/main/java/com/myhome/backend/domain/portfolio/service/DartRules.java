package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.DartClient.DartFiling;
import com.myhome.backend.domain.portfolio.entity.StockFiling.Level;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What a Korean filing means, from its name only. */
final class DartRules {

	private static final List<String> URGENT = List.of("상장폐지", "상장적격성", "관리종목", "횡령", "배임", "부도발생", "회생절차",
			"파산", "해산사유", "영업정지", "자본잠식", "감사의견");
	private static final List<String> IMPORTANT = List.of("영업(잠정)실적", "영업실적등에대한전망", "매출액또는손익구조", "사업보고서",
			"반기보고서", "분기보고서", "주요사항보고", "유상증자", "무상증자", "감자", "합병", "분할", "전환사채", "신주인수권부사채",
			"교환사채", "자기주식", "주식소각", "공급계약", "배당", "최대주주변경", "대표이사", "소송", "출자증권", "유형자산",
			"신규시설투자", "생산중단", "생산재개", "공개매수", "조회공시", "풍문또는보도", "투자판단", "매매거래정지", "불성실공시", "감사보고서",
			"채무보증", "손상차손", "벌금", "과징금");
	private static final int YEAR = 364;
	/** Quarters are about 91 days apart, so anything this close is the same quarter. */
	private static final int SAME_QUARTER_DAYS = 30;
	private static final Pattern PLANNED = Pattern.compile("(?s)공시\\s*예정일.*?(\\d{4}-\\d{2}-\\d{2})");
	private static final Pattern MEETING = Pattern.compile("(?s)일시.*?(\\d{4}-\\d{2}-\\d{2})");

	/** "4분기 실적", "결산 경영실적", "실적 발표"; not a general "경영실적" at a conference. */
	private static final Pattern RESULTS = Pattern.compile("(분기|반기|연간|결산|잠정)[^.]{0,15}실적|실적\\s*발표");

	private DartRules() {
	}

	static Level level(String name) {
		String compact = compact(name);
		if (compact.startsWith("[첨부")) {
			return Level.REFERENCE;
		}
		return URGENT.stream().anyMatch(compact::contains) ? Level.URGENT
				: IMPORTANT.stream().anyMatch(compact::contains) ? Level.IMPORTANT : Level.REFERENCE;
	}

	static boolean isResultsDateNotice(String name) {
		return compact(name).contains("결산실적공시예고");
	}

	static boolean isMeetingNotice(String name) {
		return compact(name).contains("기업설명회(IR)");
	}

	static boolean aboutResults(String meetingText) {
		return RESULTS.matcher(meetingText).find();
	}

	/** Worth looking at the earnings date again. */
	static boolean touchesEarnings(String name) {
		return isResultsDateNotice(name) || isMeetingNotice(name) || compact(name).contains("영업(잠정)실적") || isPeriodic(compact(name));
	}

	static LocalDate plannedDate(String name, String text) {
		Matcher matcher = (isResultsDateNotice(name) ? PLANNED : MEETING).matcher(text);
		return matcher.find() ? LocalDate.parse(matcher.group(1)) : null;
	}

	/** The filings that carry this company's results: early figures if it publishes them, otherwise its regular reports. */
	static List<DartFiling> results(List<DartFiling> history) {
		List<DartFiling> consolidated = select(history, name -> name.startsWith("연결재무제표기준영업(잠정)실적"));
		if (!consolidated.isEmpty()) {
			return consolidated;
		}
		List<DartFiling> own = select(history, name -> name.startsWith("영업(잠정)실적"));
		// More than that in a year is a monthly sales figure.
		return !own.isEmpty() && own.size() <= 6 ? own : select(history, DartRules::isPeriodic);
	}

	/** Last year's date plus 364 days, for the first quarter not reported yet. Null without a year of history. */
	static LocalDate estimate(List<DartFiling> results) {
		return results.stream().map(filing -> filing.filedOn().plusDays(YEAR)).sorted()
				.filter(expected -> results.stream()
						.noneMatch(filing -> Math.abs(ChronoUnit.DAYS.between(filing.filedOn(), expected)) <= SAME_QUARTER_DAYS))
				.findFirst().orElse(null);
	}

	/** Corrections start with a bracket and are not a new announcement. */
	private static List<DartFiling> select(List<DartFiling> history, Predicate<String> rule) {
		return history.stream().filter(filing -> rule.test(compact(filing.name())) && !filing.name().contains("자회사")).toList();
	}

	private static boolean isPeriodic(String compact) {
		return compact.startsWith("사업보고서") || compact.startsWith("반기보고서") || compact.startsWith("분기보고서");
	}

	private static String compact(String name) {
		return name.replaceAll("\\s", "");
	}
}
