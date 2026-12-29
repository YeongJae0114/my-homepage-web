package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.StockEvent;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StockEventRepository extends JpaRepository<StockEvent, Long> {

	List<StockEvent> findByInstrumentIdOrderByIdAsc(Long instrumentId);

	List<StockEvent> findByInstrumentIdInOrderByIdAsc(Collection<Long> instrumentIds);
}
