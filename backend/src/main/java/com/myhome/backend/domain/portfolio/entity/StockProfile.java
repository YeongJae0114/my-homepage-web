package com.myhome.backend.domain.portfolio.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Per stock: who it is at the SEC, its sectors, the owner's reminder choices, and when each source last answered. */
@Getter
@Setter
@Entity
@Table(name = "portfolio_stock_profiles")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StockProfile {

	@Id
	private Long instrumentId;

	@Column(length = 10)
	private String cik;

	@Column(length = 500)
	private String sectors;

	@Column(nullable = false)
	private boolean alertsEnabled = true;

	@Column(nullable = false)
	private boolean remindWeek = true;

	@Column(nullable = false)
	private boolean remindDay = true;

	private Instant earningsOkAt;

	@Column(length = 300)
	private String earningsError;

	private Instant filingsOkAt;

	@Column(length = 300)
	private String filingsError;

	private Instant dividendsOkAt;

	@Column(length = 300)
	private String dividendsError;

	private Instant refreshedAt;

	private LocalDate failureNotifiedOn;

	private LocalDate movedOn;

	@Column(nullable = false, updatable = false)
	private Instant createdAt;

	public StockProfile(Long instrumentId, Instant now) {
		this.instrumentId = instrumentId;
		this.createdAt = now;
	}
}
