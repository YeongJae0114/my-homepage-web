package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.GeminiReportClient;
import com.myhome.backend.domain.portfolio.client.IntegrationStatus;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ApplyRequest;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ApplyResponse;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ParseRequest;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ParseResponse;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ParsedRow;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.PreviewLine;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.PreviewRequest;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.PreviewResponse;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ScreenHolding;
import com.myhome.backend.domain.portfolio.dto.PortfolioNumbers;
import com.myhome.backend.domain.portfolio.entity.Account;
import com.myhome.backend.domain.portfolio.entity.FxRate;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import com.myhome.backend.domain.portfolio.entity.Price;
import com.myhome.backend.domain.portfolio.repository.AccountRepository;
import com.myhome.backend.domain.portfolio.repository.FxRateRepository;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.LedgerTransactionRepository;
import com.myhome.backend.domain.portfolio.repository.PriceRepository;
import com.myhome.backend.domain.portfolio.service.HoldingsCalculator.LedgerState;
import com.myhome.backend.domain.portfolio.service.HoldingsCalculator.Position;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@Service
@RequiredArgsConstructor
public class HoldingsImportServiceImpl implements HoldingsImportService {

	private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final int MAX_ROWS = 100;
	private static final int MAX_NAME = 100;

	private final GeminiReportClient geminiClient;
	private final AiUsageService aiUsageService;
	private final LedgerService ledgerService;
	private final AccountRepository accountRepository;
	private final InstrumentRepository instrumentRepository;
	private final LedgerTransactionRepository transactionRepository;
	private final PriceRepository priceRepository;
	private final FxRateRepository fxRateRepository;

	/** No transaction: the model call can take most of a minute and must not hold a DB connection. */
	@Override
	public ParseResponse parse(ParseRequest request) {
		requireJpeg(request.jpegBase64());
		if (!geminiClient.isConfigured()) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
					"Gemini 키가 설정되지 않아 캡처를 읽을 수 없습니다. 종목을 직접 추가해 비교할 수는 있습니다");
		}
		if (aiUsageService.isExhausted(IntegrationStatus.GEMINI)) {
			throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, aiUsageService.exhaustedMessage(IntegrationStatus.GEMINI));
		}
		try {
			return toResponse(JSON.readTree(geminiClient.readHoldingsImage(request.jpegBase64())));
		} catch (RuntimeException exception) {
			// The message of a JSON error can quote holdings, so only its type is logged.
			log.warn("Holdings screenshot could not be read ({})", exception.getClass().getSimpleName());
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "캡처를 읽지 못했습니다. 잠시 후 다시 시도하세요");
		}
	}

	private static void requireJpeg(String base64) {
		byte[] image;
		try {
			image = Base64.getDecoder().decode(base64);
		} catch (IllegalArgumentException exception) {
			throw new LedgerValidationException("이미지 형식이 올바르지 않습니다");
		}
		if (image.length < 3 || (image[0] & 0xFF) != 0xFF || (image[1] & 0xFF) != 0xD8 || (image[2] & 0xFF) != 0xFF) {
			throw new LedgerValidationException("JPEG 이미지만 읽을 수 있습니다");
		}
	}

	private static ParseResponse toResponse(JsonNode root) {
		JsonNode holdings = root.path("holdings");
		if (!holdings.isArray()) {
			throw new IllegalStateException("holdings is missing");
		}
		List<ParsedRow> rows = new ArrayList<>();
		for (JsonNode holding : holdings) {
			String name = text(holding, "name", MAX_NAME);
			if (name == null || rows.size() == MAX_ROWS) {
				continue;
			}
			BigDecimal quantity = number(holding, "quantity");
			BigDecimal avgPrice = number(holding, "avgPrice");
			BigDecimal purchaseAmount = number(holding, "purchaseAmount");
			if (avgPrice == null && quantity != null && purchaseAmount != null) {
				avgPrice = PortfolioNumbers.plain(purchaseAmount.divide(quantity, 4, RoundingMode.HALF_UP));
			}
			rows.add(new ParsedRow(name, text(holding, "code", 20), quantity, avgPrice,
					number(holding, "currentPrice"), "USD".equals(text(holding, "currency", 3)) ? "USD" : "KRW"));
		}
		return new ParseResponse(rows, number(root, "cash"));
	}

	private static String text(JsonNode node, String field, int maxLength) {
		String value = node.path(field).asString("").trim();
		return !StringUtils.hasText(value) || "null".equals(value) ? null
				: value.substring(0, Math.min(value.length(), maxLength));
	}

	/** Models sometimes return "1,234원" instead of 1234. Zero, negative and unreadable values count as unread. */
	private static BigDecimal number(JsonNode node, String field) {
		String digits = node.path(field).asString("").replaceAll("[,\\s원주$]", "");
		if (!digits.matches("\\d{1,13}(\\.\\d{1,12})?")) {
			return null;
		}
		BigDecimal value = PortfolioNumbers.plain(new BigDecimal(digits).setScale(8, RoundingMode.HALF_UP));
		return value.signum() > 0 ? value : null;
	}

	@Override
	@Transactional(readOnly = true)
	public PreviewResponse preview(PreviewRequest request) {
		Account account = accountRepository.findById(request.accountId())
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "계좌를 찾을 수 없습니다"));
		if (!account.getAccountType().isInvestment()) {
			throw new LedgerValidationException("투자 계좌(위탁·ISA·연금저축·IRP)만 캡처로 맞출 수 있습니다");
		}

		Map<Long, Instrument> instruments = instrumentRepository.findAll().stream()
				.collect(Collectors.toMap(Instrument::getId, instrument -> instrument));
		Map<Long, ScreenHolding> screen = new LinkedHashMap<>();
		for (ScreenHolding row : request.rows()) {
			Instrument instrument = instruments.get(row.instrumentId());
			if (instrument == null) {
				throw new ResponseStatusException(HttpStatus.NOT_FOUND, "종목을 찾을 수 없습니다");
			}
			if (screen.put(row.instrumentId(), row) != null) {
				throw new LedgerValidationException("%s 종목이 두 번 있습니다. 한 줄만 남기세요".formatted(instrument.getName()));
			}
		}

		List<LedgerTransaction> entries = transactionRepository.findByAccountIdOrderByTradeDateAscIdAsc(account.getId());
		LedgerState state = HoldingsCalculator.replay(entries);
		Map<Long, Position> held = new LinkedHashMap<>();
		state.positions().values().stream()
				.filter(position -> position.quantity().signum() > 0)
				.forEach(position -> held.put(position.instrumentId(), position));

		boolean firstImport = entries.isEmpty();
		List<PreviewLine> lines = new ArrayList<>();
		screen.values().forEach(row -> lines.add(HoldingsReconciler.compare(row, held.get(row.instrumentId()),
				latestPrice(row.instrumentId()), fxRate(instruments.get(row.instrumentId())), firstImport)));
		if (request.complete()) {
			held.values().stream()
					.filter(position -> !screen.containsKey(position.instrumentId()))
					.forEach(position -> lines.add(HoldingsReconciler.missing(position,
							latestPrice(position.instrumentId()), fxRate(instruments.get(position.instrumentId())))));
		}
		return new PreviewResponse(version(entries), firstImport,
				PortfolioNumbers.krw(state.cashByAccount().getOrDefault(account.getId(), BigDecimal.ZERO)), lines);
	}

	/** All or nothing. The version check rejects a second submit and edits made since the preview. */
	@Override
	@Transactional
	public ApplyResponse apply(ApplyRequest request) {
		if (request.transactions().stream().anyMatch(entry -> !request.accountId().equals(entry.accountId()))) {
			throw new LedgerValidationException("한 번에 한 계좌만 맞출 수 있습니다");
		}
		accountRepository.lockAllForLedgerWrite();
		String current = version(transactionRepository.findByAccountIdOrderByTradeDateAscIdAsc(request.accountId()));
		if (!current.equals(request.ledgerVersion())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "비교한 뒤 원장이 바뀌었습니다. 다시 비교하세요");
		}
		request.transactions().forEach(ledgerService::createTransaction);
		return new ApplyResponse(request.transactions().size());
	}

	private static String version(List<LedgerTransaction> entries) {
		long lastId = entries.stream().mapToLong(LedgerTransaction::getId).max().orElse(0);
		String lastUpdate = entries.stream().map(LedgerTransaction::getUpdatedAt)
				.max(Comparator.naturalOrder()).map(LocalDateTime::toString).orElse("-");
		return entries.size() + "/" + lastId + "/" + lastUpdate;
	}

	private BigDecimal latestPrice(Long instrumentId) {
		return priceRepository
				.findTopByInstrumentIdAndPriceDateLessThanEqualOrderByPriceDateDesc(instrumentId, LocalDate.now(ZONE))
				.map(Price::getClosePrice).orElse(null);
	}

	private BigDecimal fxRate(Instrument instrument) {
		if (!instrument.isForeignCurrency()) {
			return BigDecimal.ONE;
		}
		return fxRateRepository
				.findTopByCurrencyAndRateDateLessThanEqualOrderByRateDateDesc(instrument.getTradingCurrency(), LocalDate.now(ZONE))
				.map(FxRate::getRateToKrw).orElse(null);
	}
}
