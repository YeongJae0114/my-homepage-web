package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.AlertRule;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AlertRuleRepository extends JpaRepository<AlertRule, Long> {

	List<AlertRule> findAllByOrderByIdDesc();

	List<AlertRule> findByEnabledTrueOrderByIdAsc();
}
