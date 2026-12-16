package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.InvestorProfile;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InvestorProfileRepository extends JpaRepository<InvestorProfile, Short> {
}
