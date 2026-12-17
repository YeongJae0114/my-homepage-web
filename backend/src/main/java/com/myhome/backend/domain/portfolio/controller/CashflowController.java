package com.myhome.backend.domain.portfolio.controller;

import com.myhome.backend.domain.portfolio.dto.CashflowDtos.CashflowResponse;
import com.myhome.backend.domain.portfolio.service.CashflowService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Owner-only: annual/monthly dividend & interest cashflow and ISA tax-benefit tracker. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/portfolio/cashflow")
public class CashflowController {

	private final CashflowService cashflowService;

	@GetMapping
	public CashflowResponse getCashflow(@RequestParam(required = false) Integer year) {
		return cashflowService.getCashflow(year);
	}
}
