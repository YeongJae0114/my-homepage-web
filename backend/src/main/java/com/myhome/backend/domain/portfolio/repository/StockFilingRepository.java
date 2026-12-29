package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.StockFiling;
import com.myhome.backend.domain.portfolio.entity.StockFiling.Level;
import com.myhome.backend.domain.portfolio.entity.StockFiling.Notice;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface StockFilingRepository extends JpaRepository<StockFiling, Long> {

	@Query("select f.accession from StockFiling f where f.instrumentId = :instrumentId")
	Set<String> findAccessions(Long instrumentId);

	List<StockFiling> findTop60ByInstrumentIdOrderByFiledAtDesc(Long instrumentId);

	List<StockFiling> findByNoticeOrderByFiledAtAsc(Notice notice);

	boolean existsByInstrumentIdAndLevelInAndFiledAtAfter(Long instrumentId, Collection<Level> levels, Instant after);
}
