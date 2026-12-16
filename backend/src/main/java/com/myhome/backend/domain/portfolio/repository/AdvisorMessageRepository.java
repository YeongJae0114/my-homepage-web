package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.AdvisorMessage;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AdvisorMessageRepository extends JpaRepository<AdvisorMessage, Long> {

	List<AdvisorMessage> findByThreadIdOrderByIdAsc(Long threadId);
}
