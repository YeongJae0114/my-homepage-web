package com.myhome.backend.domain.portfolio.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Something with a date (or still without one) that matters for a stock. */
@Getter
@Setter
@Entity
@Table(name = "portfolio_stock_events")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StockEvent {

	public enum Type { EARNINGS, DIVIDEND, MEETING, COMPANY, CUSTOM }

	/**
	 * CONFIRMED: the company said so. LIKELY: two sources agree. ESTIMATED: one source, or they differ.
	 * UNKNOWN: no date found yet. OVERDUE: the date passed without a result.
	 */
	public enum Status { CONFIRMED, LIKELY, ESTIMATED, UNKNOWN, OVERDUE, DONE }

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false)
	private Long instrumentId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private Type eventType;

	@Column(nullable = false, length = 200)
	private String title;

	private LocalDate dateFrom;

	private LocalDate dateTo;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private Status status;

	@Column(length = 300)
	private String source;

	@Column(length = 500)
	private String sourceUrl;

	/** One item per line; a finished item starts with "[x] ". */
	@Column(length = 4000)
	private String checklist;

	@Column(nullable = false)
	private boolean userEdited;

	@Column(nullable = false)
	private boolean muted;

	@Column(length = 200)
	private String autoKey;

	@Column(length = 300)
	private String changeNote;

	private LocalDate remindedOn;

	@Column(nullable = false, updatable = false)
	private Instant createdAt;

	@Column(nullable = false)
	private Instant updatedAt;

	public StockEvent(Long instrumentId, Type eventType, String title, Status status, Instant now) {
		this.instrumentId = instrumentId;
		this.eventType = eventType;
		this.title = title.length() > 200 ? title.substring(0, 199) + "…" : title;
		this.status = status;
		this.createdAt = now;
		this.updatedAt = now;
	}

	/** The last day it can happen. */
	public LocalDate lastDate() {
		return dateTo == null ? dateFrom : dateTo;
	}
}
