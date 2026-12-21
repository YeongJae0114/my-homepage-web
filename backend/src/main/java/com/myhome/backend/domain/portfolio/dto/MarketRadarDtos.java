package com.myhome.backend.domain.portfolio.dto;

import com.myhome.backend.domain.portfolio.entity.Instrument.InstrumentType;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.Instrument.AssetClass;
import com.myhome.backend.domain.portfolio.entity.Instrument.Region;
import com.myhome.backend.domain.portfolio.entity.Instrument.TaxType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/** DTOs for US/KR non-held Market Radar (indices, sector leaders, top-traded 5) and owner Watchlist. */
public final class MarketRadarDtos {

	private MarketRadarDtos() {
	}

	public record RadarQuoteItem(
			String symbol,
			String name,
			String sector,
			Market market,
			String tradingCurrency,
			BigDecimal price,
			BigDecimal dailyChangePct,
			BigDecimal tradingValue,
			boolean held,
			boolean watched,
			Long instrumentId
	) {
	}

	public record WatchlistItem(
			Long instrumentId,
			String symbol,
			String name,
			Market market,
			String tradingCurrency,
			BigDecimal closePrice,
			BigDecimal dailyChangePct,
			LocalDate priceDate,
			boolean held,
			String watchMemo,
			int activeAlertCount
	) {
	}

	public record QuickWatchRequest(
			@NotBlank @Size(max = 20) String symbol,
			@NotBlank @Size(max = 100) String name,
			@NotNull Market market,
			InstrumentType instrumentType,
			@Size(max = 200) String watchMemo,
			AssetClass underlyingAssetClass,
			Region exposureRegion,
			Boolean fxHedged,
			TaxType taxType
	) {
	}

	public record MarketRadarResponse(
			boolean kisConfigured,
			List<RadarQuoteItem> usBenchmarks,
			List<RadarQuoteItem> usSectorLeaders,
			List<RadarQuoteItem> usTopTraded,
			List<RadarQuoteItem> krBenchmarks,
			List<RadarQuoteItem> krSectorLeaders,
			List<RadarQuoteItem> krTopTraded,
			List<WatchlistItem> watchlist,
			OffsetDateTime fetchedAt
	) {
	}
}
