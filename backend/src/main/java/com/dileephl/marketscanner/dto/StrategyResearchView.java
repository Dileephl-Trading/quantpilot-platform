package com.dileephl.marketscanner.dto;

import com.dileephl.marketscanner.service.strategy.StrategyVariant;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

public final class StrategyResearchView {
    private StrategyResearchView() {}

    public record Request(
            List<String> symbols,
            LocalDate from,
            LocalDate to,
            LocalDate validationFrom,
            BigDecimal slippageBps) {}

    public record Job(String status, String message, Report report) {}

    public record Report(
            Request request,
            List<Comparison> strategies,
            int missingMinuteBars,
            int symbolsWithNoData,
            List<String> assumptions) {}

    public record Comparison(
            StrategyVariant strategy, Metrics development, Metrics validation, Metrics fullRange) {}

    public record Metrics(
            int sessions,
            int candidates,
            int trades,
            int wins,
            BigDecimal winningTradesPnl,
            BigDecimal losingTradesPnl,
            BigDecimal grossPnl,
            BigDecimal charges,
            BigDecimal netPnl,
            BigDecimal sessionTStat,
            BigDecimal netPerTrade,
            BigDecimal netPerSession,
            BigDecimal maxDailyDrawdown,
            BigDecimal worstSession,
            int earlyStops,
            int exitsWithMissingData,
            List<Breakdown> bySide,
            List<Breakdown> bySector) {}

    public record Breakdown(String name, int trades, BigDecimal netPnl) {}

    public record VolumeAudit(
            String symbol,
            LocalDate date,
            int recordedBars,
            int matchedBars,
            int volumeMismatches,
            int comparableSignals,
            int signalMismatches,
            List<VolumeRow> bars) {}

    public record VolumeRow(
            OffsetDateTime candleStart,
            long recordedVolume,
            Long historicalVolume,
            String recordedSignal,
            String historicalSignal) {}

    public record PaperStatus(String status, LocalDate date, List<PaperSummary> strategies) {}

    public record PaperSummary(StrategyVariant strategy, int openPositions, Metrics results) {}
}
