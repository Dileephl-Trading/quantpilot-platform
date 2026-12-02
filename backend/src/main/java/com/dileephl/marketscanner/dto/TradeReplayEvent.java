package com.dileephl.marketscanner.dto;

import com.dileephl.marketscanner.model.TradeStatus;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** Represents a recorded paper-trade lifecycle event. */
public record TradeReplayEvent(
        String event,
        OffsetDateTime occurredAt,
        TradeStatus status,
        BigDecimal price,
        Long quantity,
        BigDecimal grossPnl,
        BigDecimal charges,
        BigDecimal netPnl,
        String details) {}
