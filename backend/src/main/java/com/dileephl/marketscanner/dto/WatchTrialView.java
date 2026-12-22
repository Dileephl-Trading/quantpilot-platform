package com.dileephl.marketscanner.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * @param orderSettingsOn names of the server settings that would let the app send broker orders
 * @param capital the trading profile's capital, used only for the NIFTY 50 comparison
 */
public record WatchTrialView(
        LocalDate startedOn,
        LocalDate endsOn,
        boolean finished,
        String message,
        List<String> orderSettingsOn,
        BigDecimal amountPerTrade,
        Score total,
        BigDecimal capital,
        BigDecimal benchmarkPercent,
        LocalDate benchmarkOn,
        List<StrategyRow> strategies,
        List<Suggestion> suggestions) {

    public record Score(int suggestions, int traded, int open, int winners, BigDecimal charges, BigDecimal netPnl) {}

    /** @param past null when the rule fired too rarely in the historical test to judge */
    public record StrategyRow(String strategy, Score score, PastResult past) {}

    public record PastResult(int trades, int winPercent, BigDecimal averageNetPnl) {}

    public record Suggestion(
            OffsetDateTime suggestedAt,
            String symbol,
            String type,
            String strategy,
            BigDecimal entryLow,
            BigDecimal entryHigh,
            BigDecimal stop,
            BigDecimal target,
            String status,
            BigDecimal entry,
            BigDecimal exit,
            OffsetDateTime exitedAt,
            long quantity,
            BigDecimal charges,
            BigDecimal netPnl) {}
}
