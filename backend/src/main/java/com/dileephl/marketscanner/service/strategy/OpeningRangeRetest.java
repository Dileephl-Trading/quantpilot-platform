package com.dileephl.marketscanner.service.strategy;

import com.dileephl.marketscanner.config.ScannerProperties;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.SignalEngine;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.SignalEngine.SignalType;
import com.dileephl.marketscanner.service.SignalEngine.TradeSignal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Tracks a fresh opening-range break until a later candle confirms or invalidates it. */
public final class OpeningRangeRetest {
    static final int RETEST_BARS = 3;
    private static final BigDecimal MAX_EXTENSION = new BigDecimal("2");
    private static final BigDecimal RETEST_TOLERANCE = new BigDecimal("0.20");
    private static final BigDecimal CLOSE_STRENGTH = new BigDecimal("0.65");

    private final Map<String, Setup> setups = new HashMap<>();

    public void reset() {
        setups.clear();
    }

    /** Rebuilds setup state from completed bars without publishing their decisions. */
    public void restore(
            String symbol,
            List<Candle> history,
            OffsetDateTime sessionOpen,
            Duration interval,
            ScannerProperties.Settings settings,
            SignalEngine scanner) {
        setups.remove(symbol);
        if (!settings.enabled()) return;
        int first = Math.max(settings.minimumCandles(), history.size() - RETEST_BARS);
        for (int end = first; end <= history.size(); end++) {
            List<Candle> completed = history.subList(0, end);
            if (completed.stream().noneMatch(candle -> candle.volume() > 0)) continue;
            evaluate(
                    completed,
                    scanner.evaluate(symbol, completed, settings),
                    sessionOpen,
                    settings.openingRangeCandles(),
                    interval);
        }
    }

    public Evaluation evaluate(
            List<Candle> history,
            TradeSignal signal,
            OffsetDateTime sessionOpen,
            int openingRangeCandles,
            Duration interval) {
        String symbol = signal.symbol();
        if (!hasCompleteOpeningRange(history, sessionOpen, openingRangeCandles, interval)) {
            setups.remove(symbol);
            return new Evaluation(Stage.INCOMPLETE_DATA, null, null, BigDecimal.ZERO);
        }

        Candle candle = history.getLast();
        Candle previous = history.get(history.size() - 2);
        if (!previous.timestamp().plus(interval).isEqual(candle.timestamp())) {
            setups.remove(symbol);
            return new Evaluation(Stage.INCOMPLETE_DATA, null, null, BigDecimal.ZERO);
        }

        BigDecimal range = recentRange(history);
        OrderSide cross = freshCross(previous, candle, signal);
        Setup setup = setups.get(symbol);
        if (setup != null && setup.lastCandle().isEqual(candle.timestamp())) {
            return new Evaluation(Stage.NO_FRESH_BREAKOUT, null, null, range);
        }
        if (setup != null && setup.lastCandle().isEqual(previous.timestamp())) {
            return update(symbol, setup, candle, signal, cross, range, interval);
        }
        setups.remove(symbol);
        if (cross == null || cross != signalSide(signal)) {
            return new Evaluation(Stage.NO_FRESH_BREAKOUT, null, cross, range);
        }

        BigDecimal level = rangeLevel(cross, signal);
        BigDecimal extreme = cross == OrderSide.BUY ? candle.high() : candle.low();
        BigDecimal maxDistance = range.multiply(MAX_EXTENSION);
        BigDecimal entryCap = cross == OrderSide.BUY
                ? level.add(maxDistance)
                : level.subtract(maxDistance);
        setup = new Setup(cross, level, extreme, entryCap, candle.timestamp(), candle.timestamp(), false);
        setups.put(symbol, setup);
        return new Evaluation(Stage.WAITING, setup, cross, range);
    }

    private Evaluation update(
            String symbol,
            Setup setup,
            Candle candle,
            TradeSignal signal,
            OrderSide cross,
            BigDecimal range,
            Duration interval) {
        OffsetDateTime lastRetestCandle =
                setup.breakoutCandle().plus(interval.multipliedBy(RETEST_BARS));
        if (candle.timestamp().isAfter(lastRetestCandle)) {
            setups.remove(symbol);
            return new Evaluation(
                    setup.confirmed() ? Stage.ALREADY_CONFIRMED : Stage.EXPIRED,
                    setup,
                    cross,
                    range);
        }

        boolean longSetup = setup.side() == OrderSide.BUY;
        BigDecimal extreme =
                longSetup ? setup.extreme().max(candle.high()) : setup.extreme().min(candle.low());
        boolean onBreakoutSide = outside(candle.close(), setup.level(), setup.side());
        if (!onBreakoutSide || rangeLevel(setup.side(), signal).compareTo(setup.level()) != 0) {
            setups.remove(symbol);
            return new Evaluation(
                    Stage.INVALIDATED,
                    setup.advance(candle, extreme, setup.confirmed()),
                    cross,
                    range);
        }

        BigDecimal candleExtreme = longSetup ? candle.high() : candle.low();
        if (!setup.confirmed() && outside(candleExtreme, setup.entryCap(), setup.side())) {
            setups.remove(symbol);
            return new Evaluation(
                    Stage.TOO_EXTENDED, setup.advance(candle, extreme, false), cross, range);
        }

        boolean confirmed =
                !setup.confirmed() && priceChecks(setup, candle, signal.vwap(), range).passed();
        Setup next = setup.advance(candle, extreme, confirmed || setup.confirmed());
        if (!next.confirmed() && candle.timestamp().isEqual(lastRetestCandle)) {
            setups.remove(symbol);
            return new Evaluation(Stage.EXPIRED, next, cross, range);
        }
        setups.put(symbol, next);
        Stage stage =
                confirmed
                        ? Stage.CONFIRMED
                        : next.confirmed() ? Stage.ALREADY_CONFIRMED : Stage.WAITING;
        return new Evaluation(stage, next, cross, range);
    }

    static boolean hasCompleteOpeningRange(
            List<Candle> history, OffsetDateTime open, int length, Duration interval) {
        if (history.size() < Math.max(length, 3)) return false;
        for (int i = 0; i < length; i++) {
            if (!open.plus(interval.multipliedBy(i)).isEqual(history.get(i).timestamp()))
                return false;
        }
        return true;
    }

    private static OrderSide freshCross(Candle previous, Candle current, TradeSignal signal) {
        boolean previousInside =
                previous.close().compareTo(signal.openingRangeHigh()) <= 0
                        && previous.close().compareTo(signal.openingRangeLow()) >= 0;
        if (!previousInside) return null;
        if (outside(current.close(), signal.openingRangeHigh(), OrderSide.BUY)
                && outside(current.close(), signal.vwap(), OrderSide.BUY)) return OrderSide.BUY;
        if (outside(current.close(), signal.openingRangeLow(), OrderSide.SELL)
                && outside(current.close(), signal.vwap(), OrderSide.SELL)) return OrderSide.SELL;
        return null;
    }

    static OrderSide signalSide(TradeSignal signal) {
        return switch (signal.type()) {
            case WATCH_LONG -> OrderSide.BUY;
            case WATCH_SHORT -> OrderSide.SELL;
            case NO_TRADE -> null;
        };
    }

    static BigDecimal rangeLevel(OrderSide side, TradeSignal signal) {
        return side == OrderSide.BUY ? signal.openingRangeHigh() : signal.openingRangeLow();
    }

    private static boolean outside(BigDecimal price, BigDecimal level, OrderSide side) {
        int comparison = price.compareTo(level);
        return side == OrderSide.BUY ? comparison > 0 : comparison < 0;
    }

    private static BigDecimal recentRange(List<Candle> history) {
        int start = Math.max(1, history.size() - 6);
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = start; i < history.size() - 1; i++) {
            Candle candle = history.get(i);
            BigDecimal previousClose = history.get(i - 1).close();
            sum =
                    sum.add(
                            candle.high()
                                    .max(previousClose)
                                    .subtract(candle.low().min(previousClose)));
        }
        return sum.divide(BigDecimal.valueOf(history.size() - 1L - start), 6, RoundingMode.HALF_UP);
    }

    static boolean goodClose(Candle candle, OrderSide side) {
        BigDecimal width = candle.high().subtract(candle.low());
        BigDecimal strength =
                side == OrderSide.BUY
                        ? candle.close().subtract(candle.low())
                        : candle.high().subtract(candle.close());
        return width.signum() > 0 && strength.compareTo(width.multiply(CLOSE_STRENGTH)) >= 0;
    }

    static boolean within(BigDecimal price, BigDecimal level, BigDecimal maxDistance) {
        return price.subtract(level).abs().compareTo(maxDistance) <= 0;
    }

    private static RetestPriceChecks priceChecks(
            Setup setup, Candle candle, BigDecimal vwap, BigDecimal recentRange) {
        boolean isLong = setup.side() == OrderSide.BUY;
        BigDecimal pullback = isLong ? candle.low() : candle.high();
        BigDecimal tolerance = recentRange.multiply(RETEST_TOLERANCE);
        BigDecimal extension = recentRange.multiply(MAX_EXTENSION);
        return new RetestPriceChecks(
                within(pullback, setup.level(), tolerance),
                outside(candle.close(), vwap, setup.side()),
                goodClose(candle, setup.side()),
                within(candle.close(), setup.level(), extension));
    }

    private record RetestPriceChecks(
            boolean revisitedLevel,
            boolean alignedWithVwap,
            boolean strongClose,
            boolean withinExtension) {
        boolean passed() {
            return revisitedLevel && alignedWithVwap && strongClose && withinExtension;
        }
    }

    public enum Stage {
        NO_FRESH_BREAKOUT,
        WAITING,
        CONFIRMED,
        ALREADY_CONFIRMED,
        EXPIRED,
        INVALIDATED,
        TOO_EXTENDED,
        INCOMPLETE_DATA
    }

    public record Evaluation(
            Stage stage, Setup setup, OrderSide freshCross, BigDecimal recentRange) {
        BigDecimal maximumExtension() {
            return recentRange.multiply(MAX_EXTENSION);
        }

        public boolean holdsAt(BigDecimal price) {
            return stage == Stage.CONFIRMED && outside(price, setup.level(), setup.side());
        }

        public boolean exceedsEntryCap(BigDecimal price) {
            return outside(price, setup.entryCap(), setup.side());
        }

        public List<String> failedPriceChecks(Candle candle, BigDecimal vwap) {
            RetestPriceChecks checks = priceChecks(setup, candle, vwap, recentRange);
            boolean isLong = setup.side() == OrderSide.BUY;
            List<String> failures = new ArrayList<>();
            if (!checks.revisitedLevel()) {
                BigDecimal pullback = isLong ? candle.low() : candle.high();
                failures.add(
                        "Candle %s %s missed breakout level %s by %s. Maximum distance %s."
                                .formatted(
                                        isLong ? "low" : "high",
                                        pullback.toPlainString(),
                                        setup.level().toPlainString(),
                                        pullback.subtract(setup.level())
                                                .abs()
                                                .stripTrailingZeros()
                                                .toPlainString(),
                                        recentRange
                                                .multiply(RETEST_TOLERANCE)
                                                .stripTrailingZeros()
                                                .toPlainString()));
            }
            if (!checks.alignedWithVwap()) {
                failures.add(
                        "Close %s must be %s VWAP %s."
                                .formatted(
                                        candle.close().toPlainString(),
                                        isLong ? "above" : "below",
                                        vwap.toPlainString()));
            }
            if (!checks.strongClose()) {
                BigDecimal width = candle.high().subtract(candle.low());
                BigDecimal offset = width.multiply(CLOSE_STRENGTH);
                BigDecimal threshold =
                        isLong ? candle.low().add(offset) : candle.high().subtract(offset);
                failures.add(
                        width.signum() <= 0
                                ? "Retest candle high and low were equal at "
                                        + candle.high().toPlainString()
                                        + "."
                                : "Close %s needed to be at or %s %s for a strong retest close."
                                        .formatted(
                                                candle.close().toPlainString(),
                                                isLong ? "above" : "below",
                                                threshold.stripTrailingZeros().toPlainString()));
            }
            if (!checks.withinExtension()) {
                failures.add(
                        "Close %s was too far from breakout level %s. Distance %s, maximum %s."
                                .formatted(
                                        candle.close().toPlainString(),
                                        setup.level().toPlainString(),
                                        candle.close()
                                                .subtract(setup.level())
                                                .abs()
                                                .stripTrailingZeros()
                                                .toPlainString(),
                                        maximumExtension().stripTrailingZeros().toPlainString()));
            }
            return failures;
        }

        public TradeSignal confirmedSignal(TradeSignal signal) {
            if (stage != Stage.CONFIRMED)
                throw new IllegalStateException("Retest is not confirmed");
            return signalForSetup(
                    signal,
                    List.of(
                            "Fresh, volume-confirmed breakout at " + setup.breakoutCandle(),
                            "Retest held the opening-range level at "
                                    + setup.level().toPlainString(),
                            "Confirmation candle closed away from the level and stayed aligned with"
                                    + " VWAP"));
        }

        public TradeSignal signalForSetup(TradeSignal signal, List<String> reasons) {
            return new TradeSignal(
                    signal.symbol(),
                    setup.side() == OrderSide.BUY ? SignalType.WATCH_LONG : SignalType.WATCH_SHORT,
                    signal.referencePrice(),
                    signal.vwap(),
                    signal.openingRangeHigh(),
                    signal.openingRangeLow(),
                    signal.averageVolume(),
                    signal.volumeThreshold(),
                    setup.level(),
                    reasons);
        }
    }

    public record Setup(
            OrderSide side,
            BigDecimal level,
            BigDecimal extreme,
            BigDecimal entryCap,
            OffsetDateTime breakoutCandle,
            OffsetDateTime lastCandle,
            boolean confirmed) {
        private Setup advance(Candle candle, BigDecimal newExtreme, boolean wasConfirmed) {
            return new Setup(
                    side, level, newExtreme, entryCap, breakoutCandle, candle.timestamp(), wasConfirmed);
        }
    }
}
