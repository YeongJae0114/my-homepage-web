package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.AlertRuleTrigger;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AlertRuleTriggerRepository extends JpaRepository<AlertRuleTrigger, Long> {

	List<AlertRuleTrigger> findByRuleIdIn(Collection<Long> ruleIds);

	void deleteByRuleId(Long ruleId);
}
