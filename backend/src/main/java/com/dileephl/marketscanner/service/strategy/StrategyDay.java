package com.dileephl.marketscanner.service.strategy;

import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.marketdata.SectorClassifier;
import com.dileephl.marketscanner.service.strategy.StrategySignals.Candidate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

final class StrategyDay {
    private final StrategySignals rules;
    private final TimeMatchedVolume volume;
    private final ShortHorizonSignals shortHorizon;
    private final Map<String, List<Candle>> histories = new LinkedHashMap<>();
    private final Map<StrategyVariant, StrategyBook> books = new EnumMap<>(StrategyVariant.class);

    StrategyDay(StrategyResearchParameters settings, TimeMatchedVolume volume) {
        this(settings, volume, false);
    }

    StrategyDay(StrategyResearchParameters settings, TimeMatchedVolume volume, boolean replay) {
        this.volume = volume;
        rules = new StrategySignals(settings, volume);
        shortHorizon = replay ? new ShortHorizonSignals(volume) : null;
        for (StrategyVariant variant : StrategyVariant.values()) {
            if (replay || !variant.replayOnly()) {
                books.put(variant, new StrategyBook(variant, settings));
            }
        }
    }

    void seed(String symbol, List<Candle> history) {
        histories.put(symbol, new ArrayList<>(history));
    }

    void restore(String symbol, Candle candle) {
        var series = histories.computeIfAbsent(symbol, ignored -> new ArrayList<>());
        if (series.stream().anyMatch(item -> item.timestamp().isEqual(candle.timestamp()))) return;
        series.add(candle);
        series.sort(Comparator.comparing(Candle::timestamp));
    }

    void queueOpeningBreakouts(Map<String, Candle> openingBars, OffsetDateTime availableAt) {
        OpeningRangeBreakout.queue(
                openingBars, availableAt, volume,
                book(StrategyVariant.FIVE_MINUTE_OPENING_BREAKOUT),
                book(StrategyVariant.OPENING_VOLUME_RANKED_BREAKOUT));
    }

    void addToHistory(Map<String, Candle> bars) {
        bars.forEach(this::append);
    }

    void onCompletedBars(Map<String, Candle> bars, OffsetDateTime availableAt) {
        List<Candidate> ranked = new ArrayList<>();
        bars.forEach(
                (symbol, candle) -> {
                    if (!append(symbol, candle)) return;
                    for (Candidate candidate : rules.evaluate(symbol, histories.get(symbol))) {
                        if (candidate.variant() == StrategyVariant.SECTOR_RANKED)
                            ranked.add(candidate);
                        else books.get(candidate.variant()).offer(candidate, availableAt);
                    }
                });
        rank(ranked, availableAt);
        if (shortHorizon != null) {
            shortHorizon.evaluate(bars, histories, availableAt)
                    .forEach(candidate -> book(candidate.variant()).offer(candidate, availableAt));
        }
    }

    private boolean append(String symbol, Candle candle) {
        var history = histories.computeIfAbsent(symbol, ignored -> new ArrayList<>());
        if (!history.isEmpty() && !candle.timestamp().isAfter(history.getLast().timestamp()))
            return false;
        history.add(candle);
        return true;
    }

    private void rank(List<Candidate> candidates, OffsetDateTime availableAt) {
        var rankedBook = books.get(StrategyVariant.SECTOR_RANKED);
        candidates.stream()
                .sorted(
                        Comparator.<Candidate, BigDecimal>comparing(this::relativeStrength)
                                .reversed()
                                .thenComparing(Candidate::volumeRatio, Comparator.reverseOrder())
                                .thenComparing(Candidate::symbol))
                .collect(
                        Collectors.groupingBy(
                                item ->
                                        item.sector().equals("OTHER")
                                                ? item.symbol()
                                                : item.sector(),
                                LinkedHashMap::new,
                                Collectors.toList()))
                .values()
                .forEach(
                        sector -> {
                            var selected =
                                    sector.stream()
                                            .filter(
                                                    candidate ->
                                                            rankedBook.available(
                                                                    candidate.symbol()))
                                            .findFirst()
                                            .orElse(null);
                            for (Candidate candidate : sector) {
                                if (candidate.equals(selected))
                                    rankedBook.offer(candidate, availableAt);
                                else rankedBook.omitCandidate(availableAt);
                            }
                        });
    }

    private BigDecimal relativeStrength(Candidate candidate) {
        List<BigDecimal> peers =
                histories.entrySet().stream()
                        .filter(
                                item ->
                                        !item.getKey().equals(candidate.symbol())
                                                && !candidate.sector().equals("OTHER")
                                                && candidate
                                                        .sector()
                                                        .equals(
                                                                SectorClassifier.classify(
                                                                        item.getKey())))
                        .map(Map.Entry::getValue)
                        .filter(
                                series ->
                                        series.size() >= 4
                                                && series.getLast()
                                                        .timestamp()
                                                        .plus(StrategyResearchParameters.BAR)
                                                        .isEqual(candidate.at()))
                        .map(
                                series ->
                                        series.getLast()
                                                .close()
                                                .divide(
                                                        series.get(series.size() - 4).close(),
                                                        8,
                                                        RoundingMode.HALF_UP)
                                                .subtract(BigDecimal.ONE))
                        .toList();
        BigDecimal peerReturn =
                peers.isEmpty()
                        ? BigDecimal.ZERO
                        : peers.stream()
                                .reduce(BigDecimal.ZERO, BigDecimal::add)
                                .divide(BigDecimal.valueOf(peers.size()), 8, RoundingMode.HALF_UP);
        BigDecimal excess = candidate.recentReturn().subtract(peerReturn);
        return candidate.side() == OrderSide.BUY ? excess : excess.negate();
    }

    void onMinute(Map<String, Candle> quotes, OffsetDateTime time) {
        for (var entry : books.entrySet()) {
            StrategyBook book = entry.getValue();
            book.expire(time);
            if (entry.getKey().shortHorizon()) {
                book.onShortHorizonOpen(quotes, time);
            } else {
                quotes.forEach((symbol, minute) -> {
                    if (minute.volume() > 0) book.onOpen(symbol, time, minute.open(), minute.open());
                });
            }
            if (entry.getKey().openingRangeBreakout()) {
                quotes.forEach((symbol, minute) -> {
                    if (minute.volume() > 0) book.onBreakoutWithinMinute(symbol, minute);
                });
            }
            if (entry.getKey().limitEntry()) {
                quotes.forEach((symbol, minute) -> {
                    if (minute.volume() > 0) book.onLimitWithinMinute(symbol, minute);
                });
            }
            quotes.forEach(
                    (symbol, minute) -> {
                        if (minute.volume() > 0) book.onIntraminute(symbol, minute);
                    });
        }
    }

    void onQuote(String symbol, OffsetDateTime time, BigDecimal bid, BigDecimal ask) {
        if (bid == null || ask == null || bid.signum() <= 0 || ask.compareTo(bid) < 0) return;
        for (StrategyBook book : books.values()) {
            book.expire(time);
            book.onOpen(symbol, time, bid, ask);
        }
    }

    void finish(Map<String, Candle> lastMinutes) {
        for (StrategyBook book : books.values()) book.finish(lastMinutes);
        rememberVolume();
    }

    void rememberVolume() {
        histories.forEach((symbol, bars) -> bars.forEach(bar -> volume.record(symbol, bar)));
    }

    StrategyBook book(StrategyVariant variant) {
        return books.get(variant);
    }
}
