package com.dileephl.marketscanner.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record WatchAlertView(long instrumentToken, String symbol, String type, OffsetDateTime candleStart,
        OffsetDateTime generatedAt, BigDecimal referencePrice, BigDecimal invalidationReference,
        String strategy, String timeframe, BigDecimal entryLow, BigDecimal entryHigh,
        BigDecimal targetPrice, BigDecimal rewardToRisk) {}
