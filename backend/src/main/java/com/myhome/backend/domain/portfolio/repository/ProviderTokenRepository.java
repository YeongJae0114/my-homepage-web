package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.ProviderToken;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProviderTokenRepository extends JpaRepository<ProviderToken, String> {
}
