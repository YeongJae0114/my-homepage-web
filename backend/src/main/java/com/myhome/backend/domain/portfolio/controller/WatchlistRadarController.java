package com.myhome.backend.domain.portfolio.controller;

import com.myhome.backend.domain.portfolio.dto.EconomyDtos.Commentary;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.EconomyResponse;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.MarketRadarResponse;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.QuickWatchRequest;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.WatchlistItem;
import com.myhome.backend.domain.portfolio.service.EasyCommentService;
import com.myhome.backend.domain.portfolio.service.MarketRadarService;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Owner-only: US/KR Market Radar (indices, sector leaders, top-traded 5) and Watchlist endpoints. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/portfolio")
public class WatchlistRadarController {

	private final MarketRadarService marketRadarService;
	private final EasyCommentService commentService;

	@GetMapping("/economy")
	public EconomyResponse getEconomy() {
		return commentService.economy();
	}

	/** Apart from the figures, because the AI takes several seconds. */
	@GetMapping("/economy/comment")
	public Commentary getEconomyComment() {
		return commentService.explainEconomy();
	}

	@GetMapping("/market-radar")
	public MarketRadarResponse getMarketRadar(@RequestParam(defaultValue = "false") boolean refresh) {
		return marketRadarService.getMarketRadar(refresh);
	}

	@GetMapping("/watchlist")
	public List<WatchlistItem> getWatchlist() {
		return marketRadarService.getWatchlist();
	}

	@PostMapping("/watchlist/quick-add")
	@ResponseStatus(HttpStatus.CREATED)
	public WatchlistItem quickAddWatch(@Valid @RequestBody QuickWatchRequest request) {
		return marketRadarService.quickAddWatch(request);
	}
}
