package com.myhome.backend.domain.portfolio.dto;

import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction.TransactionType;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public final class TransactionDtos {

	private TransactionDtos() {
	}

	/**
	 * amount may be omitted for BUY / SELL / OPENING(position): it is then computed from qty x price x fx +/- fee, tax.
	 * currency USD: amount, fee and tax are dollars and the account's dollar cash moves; otherwise won.
	 * Without fxRate the base rate of the trade date is used.
	 */
	public record TransactionRequest(
			@NotNull Long accountId,
			@NotNull TransactionType type,
			@NotNull LocalDate tradeDate,
			Long instrumentId,
			@Positive BigDecimal quantity,
			@Positive BigDecimal price,
			@Positive BigDecimal fxRate,
			@PositiveOrZero BigDecimal amount,
			@PositiveOrZero BigDecimal fee,
			@PositiveOrZero BigDecimal tax,
			@Size(max = 500) String memo,
			Boolean useLatestPrice,
			@Pattern(regexp = "KRW|USD") String currency
	) {
	}

	public record MemoRequest(@Size(max = 500) String memo) {
	}

	/** Moves cash between two of the owner's accounts; stored as a TRANSFER_OUT / TRANSFER_IN pair. USD: amount is dollars. */
	public record TransferRequest(
			@NotNull Long fromAccountId,
			@NotNull Long toAccountId,
			@NotNull LocalDate tradeDate,
			@NotNull @Positive BigDecimal amount,
			@Size(max = 500) String memo,
			@Pattern(regexp = "KRW|USD") String currency,
			@Positive BigDecimal fxRate
	) {
	}

	/** Won and dollars inside one account, stored like a transfer. Without amountKrw the base rate of the day is used. */
	public record ExchangeRequest(
			@NotNull Long accountId,
			@NotNull LocalDate tradeDate,
			@NotNull Boolean toUsd,
			@NotNull @Positive BigDecimal amountUsd,
			@Positive BigDecimal amountKrw,
			@Size(max = 500) String memo
	) {
	}

	/** With amountUsd the entry moved dollars; amount, fee and tax are its KRW equivalents at fxRate. */
	public record TransactionResponse(
			Long id,
			Long accountId,
			TransactionType type,
			LocalDate tradeDate,
			Long instrumentId,
			BigDecimal quantity,
			BigDecimal price,
			BigDecimal fxRate,
			BigDecimal amount,
			BigDecimal amountUsd,
			BigDecimal fee,
			BigDecimal tax,
			UUID transferGroupId,
			String memo,
			boolean editable
	) {
		/** editable: created after the latest snapshot (or no snapshot yet), so it can still be corrected. */
		public static TransactionResponse from(LedgerTransaction transaction, LocalDateTime lockedThrough) {
			return new TransactionResponse(
					transaction.getId(),
					transaction.getAccountId(),
					transaction.getType(),
					transaction.getTradeDate(),
					transaction.getInstrumentId(),
					PortfolioNumbers.plain(transaction.getQuantity()),
					PortfolioNumbers.plain(transaction.getPrice()),
					PortfolioNumbers.plain(transaction.getFxRate()),
					PortfolioNumbers.krw(transaction.getAmount()),
					PortfolioNumbers.plain(transaction.getAmountUsd()),
					PortfolioNumbers.krw(transaction.getFee()),
					PortfolioNumbers.krw(transaction.getTax()),
					transaction.getTransferGroupId(),
					transaction.getMemo(),
					lockedThrough == null || transaction.getCreatedAt() == null
							|| transaction.getCreatedAt().isAfter(lockedThrough));
		}
	}

	public record TransactionPage(List<TransactionResponse> items, int page, int size, long totalElements) {
	}

	/** Cost-basis view of the ledger. usdRate is the latest base rate, null without one. */
	public record HoldingsResponse(
			List<PositionResponse> positions,
			List<AccountBalanceResponse> balances,
			BigDecimal realizedProfit,
			BigDecimal dividendIncome,
			BigDecimal usdRate
	) {
	}

	public record PositionResponse(
			Long accountId,
			Long instrumentId,
			BigDecimal quantity,
			BigDecimal avgPriceLocal,
			BigDecimal costKrw,
			BigDecimal realizedKrw,
			BigDecimal dividendsKrw
	) {
	}

	/** cashKrw (won only) and cashUsd for regular accounts, liabilityKrw for loan accounts. */
	public record AccountBalanceResponse(Long accountId, BigDecimal cashKrw, BigDecimal cashUsd, BigDecimal liabilityKrw) {
	}
}
