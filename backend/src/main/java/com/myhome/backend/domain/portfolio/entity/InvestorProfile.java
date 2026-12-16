package com.myhome.backend.domain.portfolio.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "portfolio_investor_profile")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class InvestorProfile {

	public static final short SINGLETON_ID = 1;

	public enum Horizon { SHORT, MEDIUM, LONG }

	public enum RiskTolerance { CONSERVATIVE, BALANCED, AGGRESSIVE }

	@Id
	@Column(nullable = false)
	private Short id;

	@Column(nullable = false, precision = 19, scale = 0)
	private BigDecimal monthlyContributionKrw;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private Horizon horizon;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private RiskTolerance riskTolerance;

	@Column(length = 500)
	private String investmentGoal;

	@Column(nullable = false)
	private Instant updatedAt;

	public static InvestorProfile defaultProfile(Instant now) {
		InvestorProfile profile = new InvestorProfile();
		profile.id = SINGLETON_ID;
		profile.monthlyContributionKrw = BigDecimal.ZERO;
		profile.horizon = Horizon.LONG;
		profile.riskTolerance = RiskTolerance.BALANCED;
		profile.investmentGoal = null;
		profile.updatedAt = now;
		return profile;
	}

	public void update(
			BigDecimal monthlyContributionKrw,
			Horizon horizon,
			RiskTolerance riskTolerance,
			String investmentGoal,
			Instant now
	) {
		this.monthlyContributionKrw = monthlyContributionKrw == null ? BigDecimal.ZERO : monthlyContributionKrw;
		this.horizon = horizon == null ? Horizon.LONG : horizon;
		this.riskTolerance = riskTolerance == null ? RiskTolerance.BALANCED : riskTolerance;
		this.investmentGoal = investmentGoal;
		this.updatedAt = now;
	}
}
