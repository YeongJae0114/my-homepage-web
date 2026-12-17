package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.CashflowDtos.CashflowResponse;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.Inputs;
import java.time.LocalDate;
import java.time.ZoneId;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CashflowServiceImpl implements CashflowService {

	private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

	private final PortfolioDataLoader dataLoader;

	@Override
	public CashflowResponse getCashflow(Integer year) {
		LocalDate today = LocalDate.now(ZONE);
		Inputs inputs = dataLoader.load();
		return PortfolioCashflowCalculator.compute(inputs, today, year);
	}
}
