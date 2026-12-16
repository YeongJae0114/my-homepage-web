package com.myhome.backend.domain.portfolio.controller;

import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.AdvisorAskRequest;
import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.AdvisorThreadDetailResponse;
import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.AdvisorThreadSummaryResponse;
import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.InvestorProfileRequest;
import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.InvestorProfileResponse;
import com.myhome.backend.domain.portfolio.dto.AlertDtos.NotificationLogResponse;
import com.myhome.backend.domain.portfolio.service.AdvisorService;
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
@RequestMapping("/api/portfolio/advisor")
public class AdvisorController {

	private final AdvisorService advisorService;

	@GetMapping("/profile")
	public InvestorProfileResponse getProfile() {
		return advisorService.getProfile();
	}

	@PutMapping("/profile")
	public InvestorProfileResponse updateProfile(@Valid @RequestBody InvestorProfileRequest request) {
		return advisorService.updateProfile(request);
	}

	@GetMapping("/threads")
	public List<AdvisorThreadSummaryResponse> getThreads() {
		return advisorService.getThreads();
	}

	@GetMapping("/threads/{id}")
	public AdvisorThreadDetailResponse getThread(@PathVariable Long id) {
		return advisorService.getThread(id);
	}

	@DeleteMapping("/threads/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void deleteThread(@PathVariable Long id) {
		advisorService.deleteThread(id);
	}

	@PostMapping("/ask")
	@ResponseStatus(HttpStatus.ACCEPTED)
	public AdvisorThreadDetailResponse ask(@Valid @RequestBody AdvisorAskRequest request) {
		return advisorService.ask(request);
	}

	@PostMapping("/messages/{id}/share-discord")
	public NotificationLogResponse shareToDiscord(@PathVariable Long id) {
		return advisorService.shareMessageToDiscord(id);
	}
}
