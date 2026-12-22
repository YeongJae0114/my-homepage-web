package com.myhome.backend.domain.alex;

import com.myhome.backend.domain.alex.AlexMarketService.MarketResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** For the bedside phone only, see SecurityConfig. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/alex")
public class AlexController {

	private final AlexMarketService marketService;

	@GetMapping("/market")
	public MarketResponse market() {
		return marketService.market();
	}
}
