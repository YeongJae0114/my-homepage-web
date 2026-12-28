package com.myhome.backend.domain.portfolio.controller;

import com.myhome.backend.domain.portfolio.service.ExportPdf;
import com.myhome.backend.domain.portfolio.service.ExportPdf.Export;
import com.myhome.backend.domain.portfolio.service.PortfolioExportService;
import java.time.LocalDate;
import java.time.ZoneId;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Owner-only PDF files with the stored investment data. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/portfolio/export")
public class ExportController {

	private final PortfolioExportService exportService;

	@GetMapping("/portfolio")
	public ResponseEntity<byte[]> exportPortfolio() {
		return pdf("portfolio-data", exportService.portfolio());
	}

	@GetMapping("/prices")
	public ResponseEntity<byte[]> exportPrices() {
		return pdf("portfolio-prices", exportService.prices());
	}

	private static ResponseEntity<byte[]> pdf(String name, Export export) {
		String filename = name + "-" + LocalDate.now(ZoneId.of("Asia/Seoul")) + ".pdf";
		return ResponseEntity.ok()
				.contentType(MediaType.APPLICATION_PDF)
				.header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString())
				.body(ExportPdf.write(export));
	}
}
