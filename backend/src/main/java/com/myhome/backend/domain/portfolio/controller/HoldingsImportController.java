package com.myhome.backend.domain.portfolio.controller;

import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ApplyRequest;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ApplyResponse;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ParseRequest;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ParseResponse;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.PreviewRequest;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.PreviewResponse;
import com.myhome.backend.domain.portfolio.service.HoldingsImportService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Owner-only: match the ledger to broker-app screenshots. Only apply writes, after the owner confirms. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/portfolio/holdings-import")
public class HoldingsImportController {

	private final HoldingsImportService holdingsImportService;

	@PostMapping("/parse")
	public ParseResponse parse(@Valid @RequestBody ParseRequest request) {
		return holdingsImportService.parse(request);
	}

	@PostMapping("/preview")
	public PreviewResponse preview(@Valid @RequestBody PreviewRequest request) {
		return holdingsImportService.preview(request);
	}

	@PostMapping("/apply")
	@ResponseStatus(HttpStatus.CREATED)
	public ApplyResponse apply(@Valid @RequestBody ApplyRequest request) {
		return holdingsImportService.apply(request);
	}
}
