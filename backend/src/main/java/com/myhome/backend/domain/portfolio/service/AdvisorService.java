package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.AdvisorAskRequest;
import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.AdvisorThreadDetailResponse;
import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.AdvisorThreadSummaryResponse;
import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.InvestorProfileRequest;
import com.myhome.backend.domain.portfolio.dto.AdvisorDtos.InvestorProfileResponse;
import com.myhome.backend.domain.portfolio.dto.AlertDtos.NotificationLogResponse;
import java.util.List;

public interface AdvisorService {

	InvestorProfileResponse getProfile();

	InvestorProfileResponse updateProfile(InvestorProfileRequest request);

	List<AdvisorThreadSummaryResponse> getThreads();

	AdvisorThreadDetailResponse getThread(Long threadId);

	void deleteThread(Long threadId);

	/** Saves user question + GENERATING assistant reply immediately (202) and completes asynchronously. */
	AdvisorThreadDetailResponse ask(AdvisorAskRequest request);

	/** Scraps a completed coach reply directly to the owner's Discord mobile channel. */
	NotificationLogResponse shareMessageToDiscord(Long messageId);
}
