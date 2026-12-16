package com.myhome.backend.domain.portfolio.client;

import com.myhome.backend.domain.portfolio.entity.ProviderToken;
import com.myhome.backend.domain.portfolio.repository.ProviderTokenRepository;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Persists KIS OAuth tokens in independent transactions so failed quote calls never roll back a freshly issued token. */
@Component
@RequiredArgsConstructor
public class JpaKisTokenStore implements KisTokenStore {

	private final ProviderTokenRepository repository;

	@Override
	@Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
	public Optional<CachedToken> find(String provider) {
		return repository.findById(provider)
				.map(entity -> new CachedToken(entity.getKeyFingerprint(), entity.getAccessToken(), entity.getExpiresAt()));
	}

	@Override
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void save(String provider, CachedToken token) {
		Instant now = Instant.now();
		ProviderToken entity = repository.findById(provider)
				.map(existing -> {
					existing.update(token.keyFingerprint(), token.accessToken(), token.expiresAt(), now);
					return existing;
				})
				.orElseGet(() -> new ProviderToken(provider, token.keyFingerprint(), token.accessToken(), token.expiresAt(), now));
		repository.save(entity);
	}

	@Override
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void delete(String provider) {
		repository.deleteById(provider);
	}
}
