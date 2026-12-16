package com.myhome.backend.domain.portfolio.client;

import java.time.Instant;
import java.util.Optional;

/** Persistence abstraction for external provider OAuth tokens (DB in runtime, in-memory in unit tests). */
public interface KisTokenStore {

	Optional<CachedToken> find(String provider);

	void save(String provider, CachedToken token);

	void delete(String provider);

	record CachedToken(String keyFingerprint, String accessToken, Instant expiresAt) {
	}
}
