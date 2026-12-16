package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.NotificationLog;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface NotificationLogRepository extends JpaRepository<NotificationLog, Long> {

	List<NotificationLog> findTop30ByOrderBySentAtDesc();
}
