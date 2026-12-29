package com.myhome.backend.domain.portfolio.controller;

import com.myhome.backend.domain.portfolio.dto.StockEventDtos.EventInput;
import com.myhome.backend.domain.portfolio.dto.StockEventDtos.EventsInput;
import com.myhome.backend.domain.portfolio.dto.StockEventDtos.OverviewResponse;
import com.myhome.backend.domain.portfolio.dto.StockEventDtos.ParseRequest;
import com.myhome.backend.domain.portfolio.dto.StockEventDtos.ReminderSettings;
import com.myhome.backend.domain.portfolio.dto.StockEventDtos.StockEventsResponse;
import com.myhome.backend.domain.portfolio.service.StockEventService;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Access rule (OWNER) is enforced in SecurityConfig for /api/portfolio/**. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/portfolio")
public class StockEventController {

	private final StockEventService eventService;

	@GetMapping("/stock-events")
	public OverviewResponse getOverview() {
		return eventService.getOverview();
	}

	@GetMapping("/instruments/{instrumentId}/events")
	public StockEventsResponse getStock(@PathVariable Long instrumentId) {
		return eventService.getStock(instrumentId);
	}

	@PostMapping("/instruments/{instrumentId}/events")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void addEvents(@PathVariable Long instrumentId, @Valid @RequestBody EventsInput request) {
		eventService.addEvents(instrumentId, request.events());
	}

	@PostMapping("/instruments/{instrumentId}/events/parse")
	public List<EventInput> parse(@PathVariable Long instrumentId, @Valid @RequestBody ParseRequest request) {
		return eventService.parse(instrumentId, request.text());
	}

	@PutMapping("/instruments/{instrumentId}/event-settings")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void updateSettings(@PathVariable Long instrumentId, @RequestBody ReminderSettings request) {
		eventService.updateSettings(instrumentId, request);
	}

	@PutMapping("/stock-events/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void updateEvent(@PathVariable Long id, @Valid @RequestBody EventInput request) {
		eventService.updateEvent(id, request);
	}

	@DeleteMapping("/stock-events/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void deleteEvent(@PathVariable Long id) {
		eventService.deleteEvent(id);
	}
}
