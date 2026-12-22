package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ApplyRequest;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ApplyResponse;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ParseRequest;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ParseResponse;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.PreviewRequest;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.PreviewResponse;

public interface HoldingsImportService {

	ParseResponse parse(ParseRequest request);

	PreviewResponse preview(PreviewRequest request);

	ApplyResponse apply(ApplyRequest request);
}
