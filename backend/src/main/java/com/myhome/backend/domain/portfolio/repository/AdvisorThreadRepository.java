package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.AdvisorThread;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AdvisorThreadRepository extends JpaRepository<AdvisorThread, Long> {

	List<AdvisorThread> findTop30ByOrderByUpdatedAtDesc();
}
