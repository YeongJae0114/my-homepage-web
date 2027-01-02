package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.DashboardDtos.PeriodChange;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.EmbedField;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient.NewsHeadline;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.BriefingSource;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.HoldingAnalysis;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.MarketSpotlight;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.OpinionResult;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.ReportGroup;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.ReportSection;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.RiskAlert;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.StructuredReportContent;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.WatchlistSignal;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.EventType;
import com.myhome.backend.domain.portfolio.service.AiReportServiceImpl.SnapshotPayload;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.util.StringUtils;

/**
 * Splits a finished report into one Discord message per topic, first the market research and then the owner's
 * stocks. TOPICS holds the parts the AI writes; server-filled sections (see ReportSections) follow in their
 * group as messages of their own without any change here.
 */
final class BriefingMessages {

	private record Body(String description, List<EmbedField> fields) {
	}

	private record Report(ReportType type, SnapshotPayload snapshot, StructuredReportContent content) {
	}

	private record Topic(ReportGroup group, String name, int color, Function<Report, Body> body) {
	}

	private static final List<Topic> TOPICS = List.of(
			new Topic(ReportGroup.MARKET, "요약", DiscordNotificationSender.COLOR_MORNING_CYAN, BriefingMessages::marketSummary),
			new Topic(ReportGroup.MARKET, "호재", DiscordNotificationSender.COLOR_GAIN_RED, report -> direction(report.content(), false)),
			new Topic(ReportGroup.MARKET, "악재", DiscordNotificationSender.COLOR_LOSS_BLUE, report -> direction(report.content(), true)),
			new Topic(ReportGroup.MINE, "요약", DiscordNotificationSender.COLOR_REPORT_EMERALD, BriefingMessages::mySummary),
			new Topic(ReportGroup.MINE, "종목 진단", DiscordNotificationSender.COLOR_REPORT_EMERALD, report -> myStocks(report.content())));

	private BriefingMessages() {
	}

	static List<DiscordEmbedMessage> of(
			Long reportId, ReportType type, SnapshotPayload snapshot, StructuredReportContent content) {
		EventType eventType = switch (type) {
			case MORNING_BRIEF -> EventType.MORNING_BRIEF;
			case DAILY_BRIEF -> EventType.DAILY_BRIEF;
			case WEEKLY -> EventType.WEEKLY_REPORT;
			case ON_DEMAND -> EventType.ON_DEMAND_REPORT;
		};
		String label = switch (type) {
			case MORNING_BRIEF -> "미장";
			case DAILY_BRIEF -> "국장";
			case WEEKLY -> "주간";
			case ON_DEMAND -> "종합";
		};
		List<Topic> topics = new ArrayList<>(TOPICS);
		for (ReportSection section : content.sections() == null ? List.<ReportSection>of() : content.sections()) {
			boolean market = section.group() == ReportGroup.MARKET;
			topics.add(new Topic(market ? ReportGroup.MARKET : ReportGroup.MINE, section.title(), market
					? DiscordNotificationSender.COLOR_MORNING_CYAN
					: DiscordNotificationSender.COLOR_REPORT_EMERALD, report -> section(section)));
		}
		topics.sort(Comparator.comparing(Topic::group));
		List<DiscordEmbedMessage> messages = new ArrayList<>();
		for (Topic topic : topics) {
			Body body = topic.body().apply(new Report(type, snapshot, content));
			if (body.fields().isEmpty() && !StringUtils.hasText(body.description())) {
				continue;
			}
			messages.add(new DiscordEmbedMessage(eventType, null, reportId,
					"[%s] %s %s · %s".formatted(topic.group() == ReportGroup.MARKET ? "시장 조사" : "내 주식",
							label, topic.name(), snapshot.reportDate()),
					body.description(), topic.color(), body.fields(), topic.group() == ReportGroup.MARKET));
		}
		return messages;
	}

	private static Body marketSummary(Report report) {
		StructuredReportContent content = report.content();
		List<EmbedField> fields = new ArrayList<>();
		add(fields, "📝 쉬운 3줄 요약", content.finalEasySummary());
		add(fields, "📊 주요 지수", String.join("\n", report.snapshot().benchmarkLines()));
		add(fields, "🌐 시장 흐름", content.marketContext());
		add(fields, "📌 이미 알고 있는 기존 흐름", content.ongoingContextSummary());
		return new Body("**" + content.headline() + "**\n" + content.overallSummary(), fields);
	}

	private static Body mySummary(Report report) {
		SnapshotPayload snapshot = report.snapshot();
		StructuredReportContent content = report.content();
		List<EmbedField> fields = new ArrayList<>();
		add(fields, "🧭 코치의 추천 액션", bullets(content.actionChecklist()));
		// The two market briefings never carried the net worth, and still do not.
		boolean marketBriefing = report.type() == ReportType.MORNING_BRIEF || report.type() == ReportType.DAILY_BRIEF;
		if (!marketBriefing && snapshot.netWorthKrw() != null) {
			NumberFormat format = NumberFormat.getInstance(Locale.KOREA);
			String text = "₩" + format.format(snapshot.netWorthKrw());
			PeriodChange day = snapshot.dayChange();
			if (day != null) {
				// Money put in or taken out is not a gain, so it never shares a figure with one.
				text += "\n%d/%d 저녁 이후 투자로 번 돈 ".formatted(day.baseDate().getMonthValue(), day.baseDate().getDayOfMonth()) + signed(format, day.investmentGain());
				if (day.netContribution().signum() != 0) {
					text += "\n새로 넣거나 뺀 돈 " + signed(format, day.netContribution());
				}
			}
			add(fields, "💰 내 현재 순자산", text);
		}
		add(fields, "🔗 시장 주목주와 내 계좌", bullets(content.marketSpotlights().stream()
				.filter(item -> item != null && StringUtils.hasText(item.relationToMe()))
				.map(item -> item.name() + ": " + item.relationToMe()).toList()));
		return new Body(content.mySummary(), fields);
	}

	private static String signed(NumberFormat format, BigDecimal value) {
		return (value.signum() > 0 ? "+" : value.signum() < 0 ? "-" : "") + "₩" + format.format(value.abs());
	}

	private static Body direction(StructuredReportContent content, boolean bearish) {
		List<EmbedField> fields = new ArrayList<>();
		for (RiskAlert item : content.riskAlerts()) {
			if (item != null && isBearishAlert(item) == bearish) {
				add(fields, item.title(), withSource(item.detail(), item.sources()));
			}
		}
		for (MarketSpotlight item : content.marketSpotlights()) {
			String sentiment = item == null || item.sentiment() == null ? "" : item.sentiment().trim();
			if (!(bearish ? "BEARISH" : "BULLISH").equalsIgnoreCase(sentiment) || !StringUtils.hasText(item.whyHot())) {
				continue;
			}
			String change = StringUtils.hasText(item.changeSummary()) ? " · " + item.changeSummary() : "";
			add(fields, item.name() + change, withSource(item.whyHot(), item.sources()));
		}
		String name = bearish ? "악재" : "호재";
		return new Body(fields.isEmpty() ? "브리핑에서 확인된 " + name + " 항목이 없습니다." : "브리핑에서 정리한 " + name + "입니다.", fields);
	}

	/** One field per stock, so that a long list is split over messages instead of being cut off. */
	private static Body myStocks(StructuredReportContent content) {
		List<EmbedField> fields = new ArrayList<>();
		for (HoldingAnalysis item : content.holdingAnalyses()) {
			add(fields, item.name() + " · " + item.stance(), withNote(item.summary(), "포인트", item.watchPoint()));
		}
		for (WatchlistSignal item : content.watchlistSignals()) {
			add(fields, "⭐ " + item.name() + " · " + item.stance(), withNote(item.summary(), "메모 비교", item.actionNote()));
		}
		List<OpinionResult> opinions = content.opinionResults() == null ? List.of() : content.opinionResults();
		add(fields, "🔎 지난 의견은 맞았을까", opinions.stream()
				.map(r -> "• %s 의견 %d주 뒤: %d건 중 %d건 맞음, 평균 %s%s%%".formatted(
						r.positive() ? "긍정" : "주의", r.weeks(), r.count(), r.matched(),
						r.averageChangePct().signum() > 0 ? "+" : "", r.averageChangePct().toPlainString()))
				.collect(Collectors.joining("\n")));
		return new Body(null, fields);
	}

	private static Body section(ReportSection section) {
		return new Body(null, section.items().stream()
				.map(item -> new EmbedField(item.name(), item.facts().stream()
						.map(fact -> fact.label() + ": " + fact.value())
						.collect(Collectors.joining("\n")), false))
				.toList());
	}

	private static void add(List<EmbedField> fields, String name, String value) {
		if (StringUtils.hasText(value)) {
			fields.add(new EmbedField(name, value, false));
		}
	}

	private static String bullets(List<String> lines) {
		return lines.stream().map(line -> "• " + line).collect(Collectors.joining("\n"));
	}

	private static String withNote(String text, String label, String note) {
		return StringUtils.hasText(note) ? text + "\n" + label + ": " + note : text;
	}

	/** Shortens the text rather than the source line, so a link is never cut in half. */
	private static String withSource(String text, List<BriefingSource> sources) {
		String line = sourceLine(sources);
		if (line.length() > 700) {
			return text;
		}
		int room = 980 - line.length();
		return (text.length() <= room ? text : text.substring(0, room - 1) + "…") + line;
	}

	/** First source only: Discord fields are short, and the report page lists them all. */
	private static String sourceLine(List<BriefingSource> sources) {
		if (sources == null || sources.isEmpty()) {
			return "";
		}
		BriefingSource source = sources.get(0);
		String title = source.title().replace('[', '(').replace(']', ')');
		return "\n근거: " + source.publisher() + " · "
				+ (source.url() == null ? title : "[" + title + "](" + source.url().replace(")", "%29") + ")");
	}

	static boolean isBearishAlert(RiskAlert item) {
		if (StringUtils.hasText(item.sentiment())) {
			String upper = item.sentiment().trim().toUpperCase(Locale.ROOT);
			if (upper.contains("BEAR") || upper.contains("악재") || upper.contains("NEGATIVE") || upper.contains("RISK")) {
				return true;
			}
			if (upper.contains("BULL") || upper.contains("호재") || upper.contains("POSITIVE")) {
				return false;
			}
		}
		if ("HIGH".equalsIgnoreCase(item.severity())) {
			return true;
		}
		return MarketNewsRssClient.isBearishHeadline(
				new NewsHeadline("", item.title() == null ? "" : item.title(), item.detail() == null ? "" : item.detail(), null));
	}
}
