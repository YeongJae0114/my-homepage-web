package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.CashflowDtos.CashflowResponse;

public interface CashflowService {

	CashflowResponse getCashflow(Integer year);
}
