package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.FxInputRequest;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.IntegrationsResponse;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.OpeningBasis;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.PriceInputRequest;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.SnapshotResponse;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

public interface MarketDataService {

	void savePrices(PriceInputRequest request);

	void saveFxRates(FxInputRequest request);

	SnapshotResponse captureSnapshot();

	IntegrationsResponse getIntegrations();

	/** Reference price and FX for starting to track an existing holding from today. */
	OpeningBasis openingBasis(Instrument instrument);

	/** Held instruments that collectors should price: KIS-sourced, active, quantity > 0. */
	List<Instrument> collectionTargets(boolean domestic);

	Set<String> heldForeignCurrencies();

	/** Dates in [from, to] that already have a finalized or MANUAL price row (no backfill needed). */
	default Set<LocalDate> finalizedPriceDatesBetween(Long instrumentId, LocalDate from, LocalDate to) {
		return Set.of();
	}

	/** Earliest recorded transaction date (tracking start), or null if ledger is empty. */
	default LocalDate earliestTransactionDate() {
		return null;
	}

	/** Returns false when a MANUAL row already exists for that day (the owner's value wins). */
	default boolean recordCollectedPrice(Long instrumentId, LocalDate date, BigDecimal closePrice, boolean finalized) {
		return recordCollectedPrice(instrumentId, date, closePrice, finalized, false);
	}

	boolean recordCollectedPrice(Long instrumentId, LocalDate date, BigDecimal closePrice, boolean finalized, boolean force);

	default boolean recordCollectedFx(String currency, LocalDate date, BigDecimal rateToKrw) {
		return recordCollectedFx(currency, date, rateToKrw, false);
	}

	boolean recordCollectedFx(String currency, LocalDate date, BigDecimal rateToKrw, boolean force);
}
