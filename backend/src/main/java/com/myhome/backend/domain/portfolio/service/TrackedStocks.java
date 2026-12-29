package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.InstrumentType;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.LedgerTransactionRepository;
import com.myhome.backend.domain.portfolio.service.HoldingsCalculator.Position;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** The stocks whose events are followed: those held now, and those on the watchlist. */
@Component
@RequiredArgsConstructor
public class TrackedStocks {

	private final InstrumentRepository instrumentRepository;
	private final LedgerTransactionRepository transactionRepository;

	/** quantity is zero for a stock that is only watched. */
	public record Tracked(Instrument instrument, BigDecimal quantity) {

		public Long id() {
			return instrument.getId();
		}

		public boolean held() {
			return quantity.signum() > 0;
		}

		/** Only these file with the SEC; an ETF has no earnings of its own. */
		public boolean usStock() {
			return instrument.getMarket() != Market.KRX && instrument.getInstrumentType() == InstrumentType.STOCK;
		}

		/** Only these file with DART under their own name. */
		public boolean domesticStock() {
			return instrument.getMarket() == Market.KRX && instrument.getInstrumentType() == InstrumentType.STOCK;
		}

		public String label() {
			return "%s %s (%s)".formatted(held() ? "[보유]" : "[관심]", instrument.getName(), instrument.getSymbol());
		}
	}

	public Map<Long, Tracked> load() {
		Map<Long, BigDecimal> quantities = new HashMap<>();
		for (Position position : HoldingsCalculator.replay(transactionRepository.findAllByOrderByTradeDateAscIdAsc()).positions().values()) {
			quantities.merge(position.instrumentId(), position.quantity(), BigDecimal::add);
		}
		Map<Long, Tracked> tracked = new LinkedHashMap<>();
		for (Instrument instrument : instrumentRepository.findAllByOrderByNameAsc()) {
			BigDecimal quantity = quantities.getOrDefault(instrument.getId(), BigDecimal.ZERO);
			if (quantity.signum() > 0 || (instrument.isWatched() && instrument.isActive())) {
				tracked.put(instrument.getId(), new Tracked(instrument, quantity));
			}
		}
		return tracked;
	}
}
