package com.myhome.backend.domain.portfolio.dto;

import com.myhome.backend.domain.portfolio.dto.TransactionDtos.TransactionRequest;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction.TransactionType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/** Broker-app screenshot -> holdings -> difference from the ledger -> transactions. */
public final class HoldingsImportDtos {

	/** Base64 of about 750 KB: one request must stay under the reverse proxy's default 1 MB body limit. */
	public static final int MAX_IMAGE_BASE64 = 1_000_000;

	private HoldingsImportDtos() {
	}

	/** One JPEG per request; it is forwarded to Gemini and never stored or logged. */
	public record ParseRequest(@NotBlank @Size(max = MAX_IMAGE_BASE64) String jpegBase64) {

		@Override
		public String toString() {
			return "ParseRequest[jpegBase64=(hidden)]";
		}
	}

	/** What the screen shows. Unread fields are null; nothing here is matched to an instrument yet. */
	public record ParsedRow(
			String name,
			String code,
			BigDecimal quantity,
			BigDecimal avgPrice,
			BigDecimal currentPrice,
			String currency
	) {
	}

	public record ParseResponse(List<ParsedRow> rows, BigDecimal cash) {
	}

	/** avgPrice and currentPrice are in the instrument's trading currency. */
	public record ScreenHolding(
			@NotNull Long instrumentId,
			@NotNull @Positive BigDecimal quantity,
			@NotNull @Positive BigDecimal avgPrice,
			@Positive BigDecimal currentPrice
	) {
	}

	/** complete: the captures cover every holding, so a ledger position missing from them was probably sold. */
	public record PreviewRequest(
			@NotNull Long accountId,
			@NotNull @Size(max = 100) List<@Valid @NotNull ScreenHolding> rows,
			boolean complete
	) {
	}

	public enum Change { NEW, INCREASED, DECREASED, MISSING, SAME }

	/** Suggested entry for one instrument; type, quantity and price are null when nothing changed. */
	public record PreviewLine(
			Long instrumentId,
			Change change,
			BigDecimal ledgerQuantity,
			BigDecimal screenQuantity,
			TransactionType type,
			BigDecimal quantity,
			BigDecimal price,
			BigDecimal fxRate,
			String note
	) {
	}

	/** firstImport: the account has no entries yet, so holdings and cash become opening balances. */
	public record PreviewResponse(
			String ledgerVersion,
			boolean firstImport,
			BigDecimal ledgerCash,
			List<PreviewLine> lines
	) {
	}

	public record ApplyRequest(
			@NotNull Long accountId,
			@NotBlank String ledgerVersion,
			@NotEmpty @Size(max = 201) List<@Valid @NotNull TransactionRequest> transactions
	) {
	}

	public record ApplyResponse(int saved) {
	}
}
