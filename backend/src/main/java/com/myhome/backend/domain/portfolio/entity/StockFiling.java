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
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A filing with the SEC, or with DART (form "DART", accession is its receipt number), already seen, so the same one is never announced twice. */
@Getter
@Entity
@Table(name = "portfolio_stock_filings")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StockFiling {

	public enum Level { URGENT, IMPORTANT, REFERENCE }

	/** PENDING waits for a message; NONE never gets one (minor, or older than the first look at this stock). */
	public enum Notice { NONE, PENDING, SENT }

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false)
	private Long instrumentId;

	@Column(nullable = false, length = 30)
	private String accession;

	@Column(nullable = false, length = 20)
	private String form;

	@Column(length = 200)
	private String items;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private Level level;

	@Column(nullable = false, length = 200)
	private String title;

	@Setter
	@Column(length = 2000)
	private String summary;

	@Column(nullable = false, length = 500)
	private String url;

	@Column(nullable = false)
	private Instant filedAt;

	@Setter
	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private Notice notice;

	public StockFiling(Long instrumentId, String accession, String form, String items, Level level, String title,
			String url, Instant filedAt, Notice notice) {
		this.instrumentId = instrumentId;
		this.accession = accession;
		this.form = form;
		this.items = items;
		this.level = level;
		this.title = title;
		this.url = url;
		this.filedAt = filedAt;
		this.notice = notice;
	}
}
