package com.myhome.backend.domain.portfolio.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "portfolio_advisor_threads")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AdvisorThread {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, length = 200)
	private String title;

	@Column(nullable = false, updatable = false)
	private Instant createdAt;

	@Column(nullable = false)
	private Instant updatedAt;

	public AdvisorThread(String title, Instant now) {
		this.title = clip(title, 200);
		this.createdAt = now;
		this.updatedAt = now;
	}

	public void touch(Instant now) {
		this.updatedAt = now;
	}

	private static String clip(String text, int max) {
		if (text == null || text.isBlank()) {
			return "새 투자 상담";
		}
		String trimmed = text.trim().replaceAll("\\s+", " ");
		return trimmed.length() <= max ? trimmed : trimmed.substring(0, max - 1) + "…";
	}
}
