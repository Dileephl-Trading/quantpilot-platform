package com.dileephl.marketscanner.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** The simulated momentum portfolio beside the same money held in the NIFTY 50. */
public record MomentumPaperView(
        String status,
        boolean lastUpdateFailed,
        String message,
        LocalDate startedOn,
        LocalDate valuedOn,
        LocalDate lastReview,
        int sessionsToReview,
        BigDecimal startingCapital,
        BigDecimal cash,
        BigDecimal portfolioValue,
        BigDecimal benchmarkValue,
        BigDecimal portfolioReturnPercent,
        BigDecimal benchmarkReturnPercent,
        BigDecimal deepestFallPercent,
        BigDecimal totalCharges,
        List<HoldingView> holdings,
        List<TradeView> trades,
        List<ValueView> values) {

    public static MomentumPaperView notStarted() {
        return new MomentumPaperView(
                "NOT_STARTED", false, null, null, null, null, 0, null, null, null, null, null, null,
                null, null, List.of(), List.of(), List.of());
    }

    public record HoldingView(
            String symbol,
            long quantity,
            LocalDate boughtOn,
            BigDecimal cost,
            BigDecimal lastPrice,
            LocalDate lastPriceOn,
            BigDecimal value,
            BigDecimal unrealisedPnl) {}

    public record TradeView(
            LocalDate date,
            String symbol,
            String side,
            long quantity,
            BigDecimal price,
            BigDecimal charges,
            BigDecimal realisedPnl) {}

    public record ValueView(LocalDate date, BigDecimal portfolio, BigDecimal benchmark) {}
}
