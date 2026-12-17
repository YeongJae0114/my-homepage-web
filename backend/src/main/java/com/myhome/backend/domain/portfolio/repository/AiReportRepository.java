package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.AiReport;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportStatus;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AiReportRepository extends JpaRepository<AiReport, Long> {

	List<AiReport> findTop20ByOrderByCreatedAtDesc();

	List<AiReport> findByStatus(ReportStatus status);
}
