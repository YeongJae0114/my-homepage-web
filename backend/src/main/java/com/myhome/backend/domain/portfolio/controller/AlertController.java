package com.myhome.backend.domain.portfolio.controller;

import com.myhome.backend.domain.portfolio.dto.AlertDtos.AlertRuleRequest;
import com.myhome.backend.domain.portfolio.dto.AlertDtos.AlertRuleResponse;
import com.myhome.backend.domain.portfolio.dto.AlertDtos.NotificationLogResponse;
import com.myhome.backend.domain.portfolio.service.AlertService;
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

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/portfolio")
public class AlertController {

	private final AlertService alertService;

	@GetMapping("/alerts")
	public List<AlertRuleResponse> getRules() {
		return alertService.getRules();
	}

	@PostMapping("/alerts")
	@ResponseStatus(HttpStatus.CREATED)
	public AlertRuleResponse createRule(@Valid @RequestBody AlertRuleRequest request) {
		return alertService.createRule(request);
	}

	@PutMapping("/alerts/{id}")
	public AlertRuleResponse updateRule(@PathVariable Long id, @Valid @RequestBody AlertRuleRequest request) {
		return alertService.updateRule(id, request);
	}

	@DeleteMapping("/alerts/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void deleteRule(@PathVariable Long id) {
		alertService.deleteRule(id);
	}

	@GetMapping("/notifications/logs")
	public List<NotificationLogResponse> getNotificationLogs() {
		return alertService.getLogs();
	}

	@PostMapping("/notifications/test")
	public NotificationLogResponse sendTestNotification() {
		return alertService.sendTestNotification();
	}
}
