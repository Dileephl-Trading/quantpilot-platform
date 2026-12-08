package com.dileephl.marketscanner.service.strategy;

import static com.dileephl.marketscanner.service.strategy.StrategyResearchParameters.BAR;
import static com.dileephl.marketscanner.service.strategy.StrategyResearchParameters.RETEST_BARS;

import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.SignalEngine;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.SignalEngine.TradeSignal;
import com.dileephl.marketscanner.service.marketdata.SectorClassifier;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class StrategySignals {
    private static final BigDecimal MAX_EXTENSION = new BigDecimal("2");
    private static final BigDecimal RETEST_TOLERANCE = new BigDecimal("0.20");
    private static final BigDecimal CLOSE_STRENGTH = new BigDecimal("0.65");

    private final StrategyResearchParameters settings;
    private final TimeMatchedVolume volume;
    private final SignalEngine scanner;
    private final Map<String, WatchedBreak> watch = new HashMap<>();

    StrategySignals(StrategyResearchParameters settings, TimeMatchedVolume volume) {
        this.settings = settings;
        this.volume = volume;
        scanner = new SignalEngine(settings.scanner());
    }

    List<Candidate> evaluate(String symbol, List<Candle> history) {
        int rangeLength = settings.scanner().getOpeningRangeCandles();
        if (history.size() < settings.scanner().getMinimumCandles()
                || !openingRangeComplete(history, rangeLength)
                || history.stream().noneMatch(candle -> candle.volume() > 0)) return List.of();

        Candle current = history.getLast();
        Candle previous = history.get(history.size() - 2);
        TradeSignal signal = scanner.evaluate(symbol, history);
        BigDecimal range = recentRange(history);
        BigDecimal maxDistance = range.multiply(MAX_EXTENSION);
        BigDecimal previousVolumeRatio = ratio(current.volume(), signal.averageVolume());
        BigDecimal sameTimeRatio = ratio(current.volume(), volume.average(symbol, current));
        OffsetDateTime available = current.timestamp().plus(BAR);
        List<Candidate> candidates = new ArrayList<>();

        var oldWatch = watch.get(symbol);
        if (oldWatch != null) {
            if (!previous.timestamp().plus(BAR).isEqual(current.timestamp())) {
                watch.remove(symbol);
            } else {
                evaluateWatch(candidates, symbol, history, signal, range, oldWatch, available);
            }
        }

        OrderSide side =
                switch (signal.type()) {
                    case WATCH_LONG -> OrderSide.BUY;
                    case WATCH_SHORT -> OrderSide.SELL;
                    case NO_TRADE -> null;
                };
        if (side != null) {
            candidates.add(
                    candidate(
                            StrategyVariant.CURRENT_SCANNER,
                            symbol,
                            side,
                            current,
                            signal.invalidationReference(),
                            null,
                            null,
                            previousVolumeRatio,
                            history,
                            available));
        }

        if (!previous.timestamp().plus(BAR).isEqual(current.timestamp()))
            return List.copyOf(candidates);
        OrderSide cross = freshCross(previous, current, signal);
        if (cross == null) return List.copyOf(candidates);
        BigDecimal level =
                cross == OrderSide.BUY ? signal.openingRangeHigh() : signal.openingRangeLow();
        boolean clean = goodClose(current, cross) && within(current.close(), level, maxDistance);
        if (cross == side) {
            BigDecimal extreme = side == OrderSide.BUY ? current.high() : current.low();
            watch.put(
                    symbol,
                    new WatchedBreak(
                            side,
                            level,
                            extreme,
                            available.plus(BAR.multipliedBy(RETEST_BARS)),
                            false));
            if (clean) {
                candidates.add(
                        candidate(
                                StrategyVariant.FRESH_BREAKOUT,
                                symbol,
                                side,
                                current,
                                level,
                                null,
                                maxDistance,
                                previousVolumeRatio,
                                history,
                                available));
            }
        }
        if (clean && sameTimeRatio.compareTo(settings.scanner().getVolumeMultiplier()) >= 0) {
            for (StrategyVariant variant :
                    List.of(StrategyVariant.TIME_MATCHED_VOLUME, StrategyVariant.SECTOR_RANKED)) {
                candidates.add(
                        candidate(
                                variant,
                                symbol,
                                cross,
                                current,
                                level,
                                null,
                                maxDistance,
                                sameTimeRatio,
                                history,
                                available));
            }
        }
        return List.copyOf(candidates);
    }

    private void evaluateWatch(
            List<Candidate> candidates,
            String symbol,
            List<Candle> history,
            TradeSignal signal,
            BigDecimal recentRange,
            WatchedBreak setup,
            OffsetDateTime available) {
        if (available.isAfter(setup.expiresAt())) {
            watch.remove(symbol);
            return;
        }
        Candle current = history.getLast();
        boolean longSetup = setup.side() == OrderSide.BUY;
        BigDecimal extreme =
                longSetup
                        ? setup.extreme().max(current.high())
                        : setup.extreme().min(current.low());
        boolean inside =
                longSetup
                        ? current.close().compareTo(setup.level()) <= 0
                        : current.close().compareTo(setup.level()) >= 0;
        if (inside) {
            watch.remove(symbol);
            addReversal(
                    candidates, symbol, history, signal, setup, extreme, recentRange, available);
            return;
        }
        BigDecimal tolerance = recentRange.multiply(RETEST_TOLERANCE);
        BigDecimal pullback = longSetup ? current.low() : current.high();
        boolean revisited = within(pullback, setup.level(), tolerance);
        boolean aligned =
                longSetup
                        ? current.close().compareTo(signal.vwap()) > 0
                        : current.close().compareTo(signal.vwap()) < 0;
        BigDecimal maxDistance = recentRange.multiply(MAX_EXTENSION);
        boolean confirmed =
                !setup.retested()
                        && revisited
                        && aligned
                        && within(current.close(), setup.level(), maxDistance);
        if (confirmed) {
            candidates.add(
                    candidate(
                            StrategyVariant.CONFIRMED_RETEST,
                            symbol,
                            setup.side(),
                            current,
                            setup.level(),
                            null,
                            maxDistance,
                            BigDecimal.ZERO,
                            history,
                            available));
        }
        watch.put(
                symbol,
                new WatchedBreak(
                        setup.side(),
                        setup.level(),
                        extreme,
                        setup.expiresAt(),
                        confirmed || setup.retested()));
    }

    private void addReversal(
            List<Candidate> candidates,
            String symbol,
            List<Candle> history,
            TradeSignal signal,
            WatchedBreak setup,
            BigDecimal extreme,
            BigDecimal recentRange,
            OffsetDateTime available) {
        Candle current = history.getLast();
        if (current.close().compareTo(signal.openingRangeLow()) <= 0
                || current.close().compareTo(signal.openingRangeHigh()) >= 0) return;

        var earlier = history.subList(0, history.size() - RETEST_BARS);
        if (earlier.size() < settings.scanner().getMinimumCandles()
                || earlier.stream().noneMatch(candle -> candle.volume() > 0)) return;
        BigDecimal previousVwap = scanner.evaluate(symbol, earlier).vwap();
        if (signal.vwap()
                        .subtract(previousVwap)
                        .abs()
                        .compareTo(recentRange.multiply(new BigDecimal("0.5")))
                > 0) return;

        OrderSide side = setup.side() == OrderSide.BUY ? OrderSide.SELL : OrderSide.BUY;
        BigDecimal risk = current.close().subtract(extreme).abs();
        BigDecimal reward =
                side == OrderSide.BUY
                        ? signal.vwap().subtract(current.close())
                        : current.close().subtract(signal.vwap());
        if (reward.compareTo(
                        risk.multiply(new BigDecimal("1.5"))
                                .add(
                                        settings.friction(current.close())
                                                .multiply(BigDecimal.valueOf(2))))
                < 0) return;
        candidates.add(
                candidate(
                        StrategyVariant.FAILED_BREAKOUT_REVERSAL,
                        symbol,
                        side,
                        current,
                        extreme,
                        signal.vwap(),
                        risk.multiply(MAX_EXTENSION),
                        BigDecimal.ZERO,
                        history,
                        available));
    }

    private Candidate candidate(
            StrategyVariant variant,
            String symbol,
            OrderSide side,
            Candle candle,
            BigDecimal stop,
            BigDecimal target,
            BigDecimal maxDistance,
            BigDecimal volumeRatio,
            List<Candle> history,
            OffsetDateTime available) {
        Candle start = history.get(Math.max(0, history.size() - 4));
        BigDecimal recentReturn =
                candle.close()
                        .divide(start.close(), 8, RoundingMode.HALF_UP)
                        .subtract(BigDecimal.ONE);
        return new Candidate(
                variant,
                symbol,
                SectorClassifier.classify(symbol),
                side,
                available,
                candle.close(),
                stop,
                target,
                maxDistance,
                volumeRatio,
                recentReturn);
    }

    private boolean openingRangeComplete(List<Candle> history, int length) {
        OffsetDateTime open =
                history.getFirst()
                        .timestamp()
                        .toLocalDate()
                        .atTime(settings.open())
                        .atZone(settings.zone())
                        .toOffsetDateTime();
        for (int i = 0; i < length; i++) {
            if (!open.plus(BAR.multipliedBy(i)).isEqual(history.get(i).timestamp())) return false;
        }
        return true;
    }

    private OrderSide freshCross(Candle previous, Candle current, TradeSignal signal) {
        boolean previousInside =
                previous.close().compareTo(signal.openingRangeHigh()) <= 0
                        && previous.close().compareTo(signal.openingRangeLow()) >= 0;
        if (!previousInside) return null;
        if (current.close().compareTo(signal.openingRangeHigh()) > 0
                && current.close().compareTo(signal.vwap()) > 0) return OrderSide.BUY;
        if (current.close().compareTo(signal.openingRangeLow()) < 0
                && current.close().compareTo(signal.vwap()) < 0) return OrderSide.SELL;
        return null;
    }

    private BigDecimal recentRange(List<Candle> history) {
        int start = Math.max(1, history.size() - 6);
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = start; i < history.size() - 1; i++) {
            Candle candle = history.get(i);
            BigDecimal lastClose = history.get(i - 1).close();
            sum = sum.add(candle.high().max(lastClose).subtract(candle.low().min(lastClose)));
        }
        return sum.divide(BigDecimal.valueOf(history.size() - 1L - start), 6, RoundingMode.HALF_UP);
    }

    private boolean goodClose(Candle candle, OrderSide side) {
        BigDecimal width = candle.high().subtract(candle.low());
        BigDecimal strength =
                side == OrderSide.BUY
                        ? candle.close().subtract(candle.low())
                        : candle.high().subtract(candle.close());
        return width.signum() > 0 && strength.compareTo(width.multiply(CLOSE_STRENGTH)) >= 0;
    }

    private boolean within(BigDecimal price, BigDecimal level, BigDecimal maxDistance) {
        return price.subtract(level).abs().compareTo(maxDistance) <= 0;
    }

    private BigDecimal ratio(long actual, BigDecimal expected) {
        return expected.signum() <= 0
                ? BigDecimal.ZERO
                : BigDecimal.valueOf(actual).divide(expected, 8, RoundingMode.HALF_UP);
    }

    record Candidate(
            StrategyVariant variant,
            String symbol,
            String sector,
            OrderSide side,
            OffsetDateTime at,
            BigDecimal limit,
            BigDecimal stop,
            BigDecimal target,
            BigDecimal maxDistance,
            BigDecimal volumeRatio,
            BigDecimal recentReturn) {}

    private record WatchedBreak(
            OrderSide side,
            BigDecimal level,
            BigDecimal extreme,
            OffsetDateTime expiresAt,
            boolean retested) {}
}
