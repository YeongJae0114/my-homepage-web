package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.FxSyncResponse;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.PriceSyncResponse;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.PriceSyncScope;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import java.time.ZonedDateTime;

public interface MarketDataSyncService {

	/** On-demand sync from the owner UI/API. Rejects unconfigured keys (400) and concurrent runs (409). */
	PriceSyncResponse syncPricesOnDemand(PriceSyncScope scope, boolean force);

	FxSyncResponse syncFxRatesOnDemand(boolean force);

	/** Scheduled intraday/close collection gated by market hours. Skips when unconfigured or another sync is running. */
	void collectScheduledSession(Market market, ZonedDateTime now);

	/** Scheduled collection without market-hours gate (e.g. post-close US sweep at 07:00 KST). */
	void collectScheduledPrices(PriceSyncScope scope);

	void collectScheduledFxRates();
}
