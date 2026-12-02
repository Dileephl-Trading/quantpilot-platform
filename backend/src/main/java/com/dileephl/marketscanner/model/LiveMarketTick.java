package com.dileephl.marketscanner.model;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** A normalized, non-cumulative trade tick from a provider live feed. */
public record LiveMarketTick(
        long instrumentToken, OffsetDateTime timestamp, BigDecimal price, long quantity) {}
