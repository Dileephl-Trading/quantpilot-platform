package com.dileephl.marketscanner.service.strategy;

import com.dileephl.marketscanner.service.SignalEngine.Candle;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

final class TimeMatchedVolume {
    private final Map<Slot, NavigableMap<LocalDate, Long>> volumes = new HashMap<>();

    void record(String symbol, Candle candle) {
        var history = volumes.computeIfAbsent(slot(symbol, candle), ignored -> new TreeMap<>());
        history.put(candle.timestamp().toLocalDate(), candle.volume());
        if (history.size() > StrategyResearchParameters.MAX_VOLUME_SESSIONS)
            history.pollFirstEntry();
    }

    BigDecimal average(String symbol, Candle candle) {
        var history = volumes.get(slot(symbol, candle));
        if (history == null) return BigDecimal.ZERO;
        var previous = history.headMap(candle.timestamp().toLocalDate(), false);
        if (previous.size() < StrategyResearchParameters.MIN_VOLUME_SESSIONS)
            return BigDecimal.ZERO;
        return previous.values().stream()
                .map(BigDecimal::valueOf)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(previous.size()), 4, RoundingMode.HALF_UP);
    }

    BigDecimal openingAverage(String symbol, Candle candle, int sessions) {
        var history = volumes.get(slot(symbol, candle));
        if (history == null) return BigDecimal.ZERO;
        var previous = history.headMap(candle.timestamp().toLocalDate(), false);
        if (previous.size() < sessions) return BigDecimal.ZERO;
        return previous.descendingMap().values().stream()
                .limit(sessions)
                .map(BigDecimal::valueOf)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(sessions), 4, RoundingMode.HALF_UP);
    }

    private Slot slot(String symbol, Candle candle) {
        return new Slot(symbol, candle.timestamp().toLocalTime());
    }

    private record Slot(String symbol, LocalTime time) {}
}
