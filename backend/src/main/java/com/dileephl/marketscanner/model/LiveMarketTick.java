package com.dileephl.marketscanner.model;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** A price update with incremental trade volume and optional top-of-book prices. */
public record LiveMarketTick(
        long instrumentToken,
        OffsetDateTime timestamp,
        BigDecimal price,
        long quantity,
        boolean volumeBaseline,
        BigDecimal bid,
        BigDecimal ask) {

    public LiveMarketTick(
            long instrumentToken, OffsetDateTime timestamp, BigDecimal price, long quantity) {
        this(instrumentToken, timestamp, price, quantity, false, null, null);
    }
}
