package com.myhome.backend.domain.portfolio.dto;

import com.myhome.backend.domain.portfolio.entity.AdvisorMessage;
import com.myhome.backend.domain.portfolio.entity.AdvisorMessage.MessageStatus;
import com.myhome.backend.domain.portfolio.entity.AdvisorMessage.Role;
import com.myhome.backend.domain.portfolio.entity.AdvisorThread;
import com.myhome.backend.domain.portfolio.entity.InvestorProfile;
import com.myhome.backend.domain.portfolio.entity.InvestorProfile.Horizon;
import com.myhome.backend.domain.portfolio.entity.InvestorProfile.RiskTolerance;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

public final class AdvisorDtos {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	private AdvisorDtos() {
	}

	public record InvestorProfileRequest(
			@PositiveOrZero BigDecimal monthlyContributionKrw,
			Horizon horizon,
			RiskTolerance riskTolerance,
			@Size(max = 500) String investmentGoal
	) {
	}

	public record AdvisorContextSummary(
			BigDecimal netWorthKrw,
			BigDecimal usExposurePct,
			BigDecimal dcTotalKrw,
			BigDecimal dcRiskAssetPct,
			BigDecimal dcSafeAssetPct,
			boolean dcRiskLimitWarning,
			String topHoldingName,
			BigDecimal topHoldingWeightPct
	) {
	}

	public record InvestorProfileResponse(
			BigDecimal monthlyContributionKrw,
			Horizon horizon,
			RiskTolerance riskTolerance,
			String investmentGoal,
			AdvisorContextSummary contextSummary
	) {
		public static InvestorProfileResponse from(InvestorProfile profile, AdvisorContextSummary summary) {
			return new InvestorProfileResponse(
					PortfolioNumbers.krw(profile.getMonthlyContributionKrw()),
					profile.getHorizon(),
					profile.getRiskTolerance(),
					profile.getInvestmentGoal(),
					summary);
		}
	}

	public record AdvisorAskRequest(
			Long threadId,
			@NotBlank @Size(max = 1500) String question
	) {
	}

	public record AdvisorThreadSummaryResponse(
			Long id,
			String title,
			OffsetDateTime updatedAt
	) {
		public static AdvisorThreadSummaryResponse from(AdvisorThread thread) {
			return new AdvisorThreadSummaryResponse(
					thread.getId(),
					thread.getTitle(),
					thread.getUpdatedAt() == null ? null : OffsetDateTime.ofInstant(thread.getUpdatedAt(), SEOUL));
		}
	}

	public record AdvisorMessageResponse(
			Long id,
			Role role,
			MessageStatus status,
			String contentMarkdown,
			String modelName,
			String errorMessage,
			OffsetDateTime createdAt
	) {
		public static AdvisorMessageResponse from(AdvisorMessage msg) {
			return new AdvisorMessageResponse(
					msg.getId(),
					msg.getRole(),
					msg.getStatus(),
					msg.getContentMarkdown(),
					msg.getModelName(),
					msg.getErrorMessage(),
					msg.getCreatedAt() == null ? null : OffsetDateTime.ofInstant(msg.getCreatedAt(), SEOUL));
		}
	}

	public record AdvisorThreadDetailResponse(
			Long id,
			String title,
			List<AdvisorMessageResponse> messages,
			OffsetDateTime updatedAt
	) {
		public static AdvisorThreadDetailResponse from(AdvisorThread thread, List<AdvisorMessage> messages) {
			return new AdvisorThreadDetailResponse(
					thread.getId(),
					thread.getTitle(),
					messages.stream().map(AdvisorMessageResponse::from).toList(),
					thread.getUpdatedAt() == null ? null : OffsetDateTime.ofInstant(thread.getUpdatedAt(), SEOUL));
		}
	}
}
