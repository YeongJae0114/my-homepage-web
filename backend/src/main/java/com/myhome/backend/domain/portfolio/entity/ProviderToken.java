package com.myhome.backend.domain.portfolio.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Cached OAuth token for an external market-data provider.
 * Stores a SHA-256 fingerprint of (baseUrl, appKey) so rotating keys or switching environments invalidates the cache.
 */
@Getter
@Entity
@Table(name = "portfolio_provider_tokens")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ProviderToken {

	@Id
	@Column(nullable = false, length = 20)
	private String provider;

	@Column(nullable = false, length = 64)
	private String keyFingerprint;

	@Column(nullable = false, columnDefinition = "text")
	private String accessToken;

	@Column(nullable = false)
	private Instant expiresAt;

	@Column(nullable = false)
	private Instant updatedAt;

	public ProviderToken(String provider, String keyFingerprint, String accessToken, Instant expiresAt, Instant updatedAt) {
		this.provider = provider;
		this.keyFingerprint = keyFingerprint;
		this.accessToken = accessToken;
		this.expiresAt = expiresAt;
		this.updatedAt = updatedAt;
	}

	public void update(String keyFingerprint, String accessToken, Instant expiresAt, Instant updatedAt) {
		this.keyFingerprint = keyFingerprint;
		this.accessToken = accessToken;
		this.expiresAt = expiresAt;
		this.updatedAt = updatedAt;
	}
}
