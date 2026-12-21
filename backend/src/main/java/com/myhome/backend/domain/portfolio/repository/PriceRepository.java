package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.Price;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PriceRepository extends JpaRepository<Price, Long> {

	Optional<Price> findByInstrumentIdAndPriceDate(Long instrumentId, LocalDate priceDate);

	Optional<Price> findTopByInstrumentIdAndPriceDateLessThanEqualOrderByPriceDateDesc(Long instrumentId, LocalDate date);

	List<Price> findTop2ByInstrumentIdOrderByPriceDateDesc(Long instrumentId);

	List<Price> findTop60ByInstrumentIdOrderByPriceDateDesc(Long instrumentId);

	List<Price> findByInstrumentIdInAndPriceDateGreaterThanEqualOrderByInstrumentIdAscPriceDateDesc(
			Collection<Long> instrumentIds, LocalDate from);

	List<Price> findByInstrumentIdAndPriceDateGreaterThanEqualOrderByPriceDateAsc(Long instrumentId, LocalDate from);

	List<Price> findByInstrumentIdOrderByPriceDateAsc(Long instrumentId);

	List<Price> findByInstrumentIdAndPriceDateBetween(Long instrumentId, LocalDate from, LocalDate to);

	boolean existsByCapturedAtAfter(LocalDateTime capturedAt);
}
