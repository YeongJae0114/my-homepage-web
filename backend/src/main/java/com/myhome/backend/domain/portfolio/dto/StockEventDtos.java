package com.myhome.backend.domain.portfolio.dto;

import com.myhome.backend.domain.portfolio.entity.StockEvent;
import com.myhome.backend.domain.portfolio.entity.StockEvent.Status;
import com.myhome.backend.domain.portfolio.entity.StockEvent.Type;
import com.myhome.backend.domain.portfolio.entity.StockFiling;
import com.myhome.backend.domain.portfolio.entity.StockFiling.Level;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class StockEventDtos {

	private StockEventDtos() {
	}

	/** Without dateFrom it is something to check at any time. checklist: one item per line. */
	public record EventInput(
			@NotBlank(message = "제목을 입력하세요") @Size(max = 200, message = "제목은 200자까지입니다") String title,
			LocalDate dateFrom,
			LocalDate dateTo,
			boolean confirmed,
			@Size(max = 4000, message = "확인할 내용은 4,000자까지입니다") String checklist,
			boolean muted,
			boolean done
	) {
	}

	public record EventsInput(@NotEmpty @Size(max = 60, message = "한 번에 60개까지 등록할 수 있습니다") List<@Valid @NotNull EventInput> events) {
	}

	public record ParseRequest(@NotBlank(message = "내용을 붙여넣으세요") @Size(max = 12000, message = "12,000자까지 붙여넣을 수 있습니다") String text) {
	}

	public record ReminderSettings(boolean alertsEnabled, boolean remindWeek, boolean remindDay) {
	}

	/** automatic: found by the server, so it can be corrected or muted but not deleted. */
	public record EventResponse(Long id, Long instrumentId, String stockName, Type type, String title, LocalDate dateFrom,
			LocalDate dateTo, Status status, String source, String sourceUrl, String checklist, boolean muted, boolean automatic) {

		public static EventResponse from(StockEvent event, String stockName) {
			return new EventResponse(event.getId(), event.getInstrumentId(), stockName, event.getEventType(), event.getTitle(),
					event.getDateFrom(), event.getDateTo(), event.getStatus(), event.getSource(), event.getSourceUrl(),
					event.getChecklist(), event.isMuted(), event.getEventType() != Type.CUSTOM);
		}
	}

	public record FilingResponse(Long id, String form, Level level, String title, String summary, String url, Instant filedAt) {

		public static FilingResponse from(StockFiling filing) {
			return new FilingResponse(filing.getId(), filing.getForm(), filing.getLevel(), filing.getTitle(),
					filing.getSummary(), filing.getUrl(), filing.getFiledAt());
		}
	}

	/** OFF: this kind of source does not apply or is not connected; note says why. WAITING: not asked yet. */
	public enum SourceState { OK, FAILED, WAITING, OFF }

	public record SourceCheck(String name, SourceState state, Instant okAt, String note) {
	}

	/** settings is null until the first collection. */
	public record StockEventsResponse(boolean tracked, String sectors, ReminderSettings settings,
			List<SourceCheck> sources, List<EventResponse> events, List<FilingResponse> filings) {
	}

	public record StockSources(Long instrumentId, String stockName, List<SourceCheck> sources) {
	}

	public record OverviewResponse(List<EventResponse> events, List<StockSources> stocks) {
	}
}
