package com.dileephl.marketscanner.service.strategy;

import com.dileephl.marketscanner.dto.StrategyResearchView.PaperStatus;
import com.dileephl.marketscanner.dto.StrategyResearchView.PaperSummary;
import com.dileephl.marketscanner.model.LiveMarketTick;
import com.dileephl.marketscanner.service.SignalEngine.Candle;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/** Simulates trades from live quotes using independent, in-memory positions. */
@Service
public class StrategyPaperService {
    private static final int BATCH_SECONDS = 3;
    private static final int MAX_BATCH_AGE_SECONDS = 30;
    private static final int MAX_QUOTE_AGE_SECONDS = 5;
    private static final BigDecimal SLIPPAGE_BPS = BigDecimal.ONE;

    private final StrategyResearchService research;
    private final NavigableMap<OffsetDateTime, Map<String, Candle>> completed = new TreeMap<>();
    private StrategyResearchParameters parameters;
    private TimeMatchedVolume volume;
    private StrategyDay day;
    private LocalDate date;
    private volatile boolean enabled;

    public StrategyPaperService(StrategyResearchService research) {
        this.research = research;
    }

    public boolean enabled() {
        return enabled;
    }

    public synchronized PaperStatus start(Map<String, List<Candle>> seeds) {
        if (enabled) return status();
        parameters = research.parameters(SLIPPAGE_BPS);
        volume = research.paperVolume(parameters, seeds.keySet());
        seedSession(seeds);
        enabled = true;
        return status();
    }

    public synchronized void monitorStarted(Map<String, List<Candle>> seeds) {
        if (!enabled) return;
        if (!LocalDate.now(parameters.zone()).equals(date)) {
            day.rememberVolume();
            seedSession(seeds);
        } else {
            seeds.forEach(day::seed);
        }
    }

    public synchronized PaperStatus stop() {
        enabled = false;
        completed.clear();
        return status();
    }

    public synchronized void addBar(String symbol, Candle candle) {
        if (!enabled || !date.equals(candle.timestamp().toLocalDate())) return;
        var end = candle.timestamp().plus(StrategyResearchParameters.BAR);
        completed.computeIfAbsent(end, ignored -> new LinkedHashMap<>()).put(symbol, candle);
    }

    public synchronized void repairHistory(String symbol, Candle candle) {
        if (enabled && date.equals(candle.timestamp().toLocalDate())) day.restore(symbol, candle);
    }

    public synchronized void quote(String symbol, LiveMarketTick tick) {
        if (!enabled) return;
        OffsetDateTime received = OffsetDateTime.now(parameters.zone());
        OffsetDateTime quoteTime =
                tick.timestamp().atZoneSameInstant(parameters.zone()).toOffsetDateTime();
        if (!date.equals(received.toLocalDate())
                || quoteTime.isBefore(received.minusSeconds(MAX_QUOTE_AGE_SECONDS))
                || quoteTime.isAfter(received.plusSeconds(1))) return;
        while (!completed.isEmpty()
                && !completed.firstKey().plusSeconds(BATCH_SECONDS).isAfter(received)) {
            var batch = completed.pollFirstEntry();
            if (!batch.getKey().plusSeconds(MAX_BATCH_AGE_SECONDS).isBefore(received)) {
                day.onCompletedBars(batch.getValue(), received);
            } else {
                day.addToHistory(batch.getValue());
            }
        }
        day.onQuote(symbol, received, tick.bid(), tick.ask());
    }

    public synchronized PaperStatus status() {
        if (day == null) return new PaperStatus("STOPPED", null, List.of());
        return new PaperStatus(
                enabled ? "RUNNING" : "STOPPED",
                date,
                Arrays.stream(StrategyVariant.values())
                        .filter(variant -> variant != StrategyVariant.FIVE_MINUTE_OPENING_BREAKOUT)
                        .map(
                                variant -> {
                                    var book = day.book(variant);
                                    var metrics = new StrategyMetrics();
                                    metrics.add(book);
                                    return new PaperSummary(
                                            variant, book.openPositions(), metrics.view());
                                })
                        .toList());
    }

    private void seedSession(Map<String, List<Candle>> seeds) {
        LocalDate newDate = LocalDate.now(parameters.zone());
        var next = new StrategyDay(parameters, volume);
        seeds.forEach(next::seed);
        completed.clear();
        date = newDate;
        day = next;
    }
}
