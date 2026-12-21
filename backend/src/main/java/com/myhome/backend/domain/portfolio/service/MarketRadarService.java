package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.MarketRadarResponse;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.QuickWatchRequest;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.WatchlistItem;
import java.util.List;

public interface MarketRadarService {

	MarketRadarResponse getMarketRadar(boolean forceRefresh);

	void warmMarketRadarAsync();

	List<WatchlistItem> getWatchlist();

	WatchlistItem quickAddWatch(QuickWatchRequest request);
}
