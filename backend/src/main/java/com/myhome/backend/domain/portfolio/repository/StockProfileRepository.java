package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.StockProfile;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StockProfileRepository extends JpaRepository<StockProfile, Long> {
}
