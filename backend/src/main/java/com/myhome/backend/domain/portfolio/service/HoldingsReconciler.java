package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.Change;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.PreviewLine;
import com.myhome.backend.domain.portfolio.dto.HoldingsImportDtos.ScreenHolding;
import com.myhome.backend.domain.portfolio.dto.PortfolioNumbers;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction.TransactionType;
import com.myhome.backend.domain.portfolio.service.HoldingsCalculator.Position;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Pure comparison of one holding as the broker shows it with the same holding in the ledger.
 * The source of the broker side does not matter (screenshot today, an account API later).
 */
public final class HoldingsReconciler {

	/** A derived buy price further than this from the market price usually means misread numbers or missed trades. */
	private static final BigDecimal MAX_DEVIATION = new BigDecimal("0.3");
	private static final BigDecimal SAME_AVERAGE = new BigDecimal("0.01");

	private HoldingsReconciler() {
	}

	/**
	 * @param held        ledger position, or null when the ledger never held it
	 * @param latestPrice stored market price, or null
	 * @param fxRate      1 for KRW instruments; null when no rate is stored
	 */
	public static PreviewLine compare(
			ScreenHolding screen, Position held, BigDecimal latestPrice, BigDecimal fxRate, boolean firstImport) {
		BigDecimal before = held == null ? BigDecimal.ZERO : held.quantity();
		BigDecimal difference = screen.quantity().subtract(before);
		BigDecimal market = screen.currentPrice() != null ? screen.currentPrice() : latestPrice;
		BigDecimal fallback = market != null ? market : screen.avgPrice();
		String fallbackName = market != null ? "현재가" : "평단";

		if (difference.signum() == 0) {
			BigDecimal gap = held.avgPriceLocal().subtract(screen.avgPrice()).abs();
			String note = gap.compareTo(screen.avgPrice().multiply(SAME_AVERAGE)) <= 0 ? null
					: "수량은 같지만 평단이 다릅니다. 원장 평단 "
							+ PortfolioNumbers.plain(held.avgPriceLocal().setScale(2, RoundingMode.HALF_UP)).toPlainString();
			return line(screen, before, Change.SAME, null, null, null, null, note);
		}
		if (before.signum() == 0) {
			return line(screen, before, Change.NEW, firstImport ? TransactionType.OPENING : TransactionType.BUY,
					difference, screen.avgPrice(), fxRate, null);
		}
		if (difference.signum() < 0) {
			return line(screen, before, Change.DECREASED, TransactionType.SELL, difference.negate(), fallback, fxRate,
					"실제 매도가는 화면에 없어 " + fallbackName + "로 채웠습니다");
		}

		BigDecimal bought = screen.quantity().multiply(screen.avgPrice()).subtract(held.costLocal())
				.divide(difference, HoldingsCalculator.SCALE, RoundingMode.HALF_UP);
		boolean plausible = bought.signum() > 0
				&& bought.subtract(fallback).abs().compareTo(fallback.multiply(MAX_DEVIATION)) <= 0;
		return line(screen, before, Change.INCREASED, TransactionType.BUY, difference, plausible ? bought : fallback, fxRate,
				plausible ? "평단 변화로 계산한 매수가입니다"
						: "평단 변화로 매수가를 계산할 수 없어 " + fallbackName + "로 채웠습니다");
	}

	/** Ledger position that complete captures do not show. */
	public static PreviewLine missing(Position held, BigDecimal latestPrice, BigDecimal fxRate) {
		return new PreviewLine(held.instrumentId(), Change.MISSING, PortfolioNumbers.plain(held.quantity()), BigDecimal.ZERO,
				TransactionType.SELL, PortfolioNumbers.plain(held.quantity()),
				price(latestPrice != null ? latestPrice : held.avgPriceLocal()), fxRate,
				"캡처에 없는 종목입니다. 모두 팔았을 때만 선택하세요");
	}

	private static PreviewLine line(ScreenHolding screen, BigDecimal before, Change change, TransactionType type,
			BigDecimal quantity, BigDecimal price, BigDecimal fxRate, String note) {
		return new PreviewLine(screen.instrumentId(), change, PortfolioNumbers.plain(before),
				PortfolioNumbers.plain(screen.quantity()), type, PortfolioNumbers.plain(quantity), price(price), fxRate, note);
	}

	private static BigDecimal price(BigDecimal value) {
		return PortfolioNumbers.plain(PortfolioNumbers.price(value));
	}
}
