package com.myhome.backend.domain.portfolio.controller;

import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.StockJudgement;
import com.myhome.backend.domain.portfolio.service.EasyCommentService;
import com.myhome.backend.domain.portfolio.service.InstrumentInsightService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/portfolio")
public class InsightController {

	private final InstrumentInsightService insightService;
	private final EasyCommentService commentService;

	@GetMapping("/instruments/{id}/insight")
	public InstrumentInsightResponse getInstrumentInsight(
			@PathVariable Long id,
			@RequestParam(defaultValue = "3M") String range
	) {
		return insightService.getInsight(id, range);
	}

	@GetMapping("/instruments/{id}/judgement")
	public StockJudgement getInstrumentJudgement(@PathVariable Long id) {
		return commentService.judgeStock(id);
	}
}
