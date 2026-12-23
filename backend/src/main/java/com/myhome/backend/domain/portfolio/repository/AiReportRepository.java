package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.AiReport;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportStatus;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AiReportRepository extends JpaRepository<AiReport, Long> {

	List<AiReport> findTop20ByOrderByCreatedAtDesc();

	List<AiReport> findByStatus(ReportStatus status);

	boolean existsByReportTypeAndReportDateAndStatus(ReportType reportType, LocalDate reportDate, ReportStatus status);

	List<AiReport> findByStatusAndReportDateGreaterThanEqualOrderByCreatedAtAsc(ReportStatus status, LocalDate fromDate);

	Page<AiReport> findByReportTypeInAndReportDateBetweenOrderByCreatedAtDesc(
			Collection<ReportType> reportTypes,
			LocalDate fromDate,
			LocalDate toDate,
			Pageable pageable
	);

	@Query("""
			select r.reportType, count(r)
			from AiReport r
			where r.reportDate between :fromDate and :toDate
			group by r.reportType
			""")
	List<Object[]> countByReportTypeBetween(@Param("fromDate") LocalDate fromDate, @Param("toDate") LocalDate toDate);
}
