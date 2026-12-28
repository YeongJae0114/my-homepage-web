package com.myhome.backend.domain.portfolio.repository;

import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.repository.query.Param;

public interface LedgerTransactionRepository
		extends JpaRepository<LedgerTransaction, Long>, JpaSpecificationExecutor<LedgerTransaction> {

	/** Replay order: by trade date, then insertion order within a day. */
	List<LedgerTransaction> findAllByOrderByTradeDateAscIdAsc();

	List<LedgerTransaction> findByAccountIdOrderByTradeDateAscIdAsc(Long accountId);

	List<LedgerTransaction> findByInstrumentIdOrderByTradeDateAscIdAsc(Long instrumentId);

	List<LedgerTransaction> findByTransferGroupId(UUID transferGroupId);

	boolean existsByAccountId(Long accountId);

	boolean existsByInstrumentId(Long instrumentId);

	/** Leaves updated_at alone, so a memo does not trigger a new snapshot. */
	@Modifying
	@Query("update LedgerTransaction t set t.memo = :memo where t.id = :id")
	int updateMemo(@Param("id") Long id, @Param("memo") String memo);

	boolean existsByUpdatedAtAfter(java.time.LocalDateTime updatedAt);
}
