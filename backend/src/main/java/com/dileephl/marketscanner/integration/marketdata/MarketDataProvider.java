package com.dileephl.marketscanner.integration.marketdata;

import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.service.SignalEngine.Candle;

import java.time.OffsetDateTime;
import java.util.List;

/** Provides broker-neutral market data. */
public interface MarketDataProvider {
    String providerName();

    /**
     * The provider's complete instrument-master payload. Persistence and filtering stay
     * provider-neutral.
     */
    String instrumentMasterCsv();

    List<Candle> historicalCandles(
            long instrumentToken, CandleInterval interval, OffsetDateTime from, OffsetDateTime to);
}
