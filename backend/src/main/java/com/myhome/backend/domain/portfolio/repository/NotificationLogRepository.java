package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.NotificationLog;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.DeliveryStatus;
import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface NotificationLogRepository extends JpaRepository<NotificationLog, Long> {

	List<NotificationLog> findTop30ByOrderBySentAtDesc();

	List<NotificationLog> findByStatusAndErrorMessageAndSentAtAfterOrderByIdAsc(
			DeliveryStatus status, String errorMessage, Instant sentAt);

	boolean existsByTitleAndStatusAndSentAtAfter(String title, DeliveryStatus status, Instant sentAt);
}
