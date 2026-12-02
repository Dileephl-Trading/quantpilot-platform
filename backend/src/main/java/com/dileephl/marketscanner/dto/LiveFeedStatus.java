package com.dileephl.marketscanner.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Map;

public record LiveFeedStatus(
        String provider,
        String state,
        int subscribedInstruments,
        int maxSupportedInstruments,
        OffsetDateTime connectedAt,
        OffsetDateTime lastTickAt,
        Map<Long, BigDecimal> latestPrices,
        String lastError) {}
