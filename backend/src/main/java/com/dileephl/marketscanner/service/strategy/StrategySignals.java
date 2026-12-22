package com.dileephl.marketscanner.service.strategy;

import static com.dileephl.marketscanner.service.strategy.OpeningRangeRetest.RETEST_BARS;
import static com.dileephl.marketscanner.service.strategy.OpeningRangeRetest.goodClose;
import static com.dileephl.marketscanner.service.strategy.OpeningRangeRetest.rangeLevel;
import static com.dileephl.marketscanner.service.strategy.OpeningRangeRetest.signalSide;
import static com.dileephl.marketscanner.service.strategy.OpeningRangeRetest.within;
import static com.dileephl.marketscanner.service.strategy.StrategyResearchParameters.BAR;

import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.SignalEngine;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.SignalEngine.TradeSignal;
import com.dileephl.marketscanner.service.marketdata.SectorClassifier;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

final class StrategySignals {
    private static final BigDecimal VWAP_TOLERANCE = new BigDecimal("0.2");
    private static final BigDecimal PULLBACK_STOP_BUFFER = new BigDecimal("0.1");

    private final StrategyResearchParameters settings;
    private final TimeMatchedVolume volume;
    private final SignalEngine scanner;
    private final OpeningRangeRetest retests = new OpeningRangeRetest();

    StrategySignals(StrategyResearchParameters settings, TimeMatchedVolume volume) {
        this.settings = settings;
        this.volume = volume;
        scanner = new SignalEngine(settings.scanner());
    }

    List<Candidate> evaluate(String symbol, List<Candle> history) {
        int rangeLength = settings.scanner().getOpeningRangeCandles();
        if (history.size() < settings.scanner().getMinimumCandles()
                || history.stream().noneMatch(candle -> candle.volume() > 0)) return List.of();

        Candle current = history.getLast();
        OffsetDateTime open =
                current.timestamp()
                        .atZoneSameInstant(settings.zone())
                        .toLocalDate()
                        .atTime(settings.open())
                        .atZone(settings.zone())
                        .toOffsetDateTime();
        if (!OpeningRangeRetest.hasCompleteOpeningRange(history, open, rangeLength, BAR))
            return List.of();
        TradeSignal signal = scanner.evaluate(symbol, history);
        var retest = retests.evaluate(history, signal, open, rangeLength, BAR);
        BigDecimal maxDistance = retest.maximumExtension();
        BigDecimal previousVolumeRatio = ratio(current.volume(), signal.averageVolume());
        BigDecimal sameTimeRatio = ratio(current.volume(), volume.average(symbol, current));
        OffsetDateTime available = current.timestamp().plus(BAR);
        List<Candidate> candidates = new ArrayList<>();

        if (retest.stage() == OpeningRangeRetest.Stage.INVALIDATED) {
            addReversal(candidates, symbol, history, signal, retest, available);
        } else if (retest.stage() == OpeningRangeRetest.Stage.CONFIRMED) {
            candidates.add(
                    candidate(
                            StrategyVariant.CONFIRMED_RETEST,
                            symbol,
                            retest.setup().side(),
                            current,
                            retest.setup().level(),
                            null,
                            retest.setup().entryCap().subtract(retest.setup().level()).abs(),
                            BigDecimal.ZERO,
                            history,
                            available));
            // The confirmation candle can already have traded through the live stop at the level.
            OrderSide retestSide = retest.setup().side();
            BigDecimal level = retest.setup().level();
            BigDecimal buffer = retest.recentRange().multiply(PULLBACK_STOP_BUFFER);
            BigDecimal stop =
                    retestSide == OrderSide.BUY
                            ? level.min(current.low()).subtract(buffer)
                            : level.max(current.high()).add(buffer);
            if (stop.signum() > 0) {
                candidates.add(
                        candidate(
                                StrategyVariant.RETEST_STRUCTURE_STOP,
                                symbol,
                                retestSide,
                                current,
                                stop,
                                null,
                                retest.setup().entryCap().subtract(stop).abs(),
                                BigDecimal.ZERO,
                                history,
                                available));
            }
        }

        OrderSide side = signalSide(signal);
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

        addVwapPullback(candidates, symbol, history, signal.vwap(), retest.recentRange(), available);
        addResearchCandidates(candidates, symbol, history, signal.vwap(), available);

        OrderSide cross = retest.freshCross();
        if (cross == null) return List.copyOf(candidates);
        BigDecimal level = rangeLevel(cross, signal);
        boolean clean = goodClose(current, cross) && within(current.close(), level, maxDistance);
        if (cross == side && clean) {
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

    private void addResearchCandidates(
            List<Candidate> candidates, String symbol, List<Candle> history, BigDecimal sessionVwap,
            OffsetDateTime available) {
        Candle current = history.getLast();
        int size = history.size();
        if (size < 3 || current.volume() == 0) return;
        Candle previous = history.get(size - 2);
        Candle older = history.get(size - 3);
        if (!older.timestamp().plus(BAR).isEqual(previous.timestamp())
                || !previous.timestamp().plus(BAR).isEqual(current.timestamp())) return;

        BigDecimal recentLow = current.low().min(previous.low());
        BigDecimal recentHigh = current.high().max(previous.high());
        if (previous.high().compareTo(older.high()) < 0
                && previous.low().compareTo(older.low()) > 0) {
            addCross(candidates, StrategyVariant.INSIDE_BAR_BREAKOUT, symbol, history, available,
                    outside(current.close(), previous.low(), previous.high()),
                    previous.low(), previous.high());
        }

        var priorBars = history.subList(0, size - 1);
        if (priorBars.stream().anyMatch(bar -> bar.volume() > 0)) {
            BigDecimal priorVwap = SignalEngine.sessionVwap(priorBars);
            addCross(candidates, StrategyVariant.VWAP_CROSSOVER, symbol, history, available,
                    crossing(previous.close().compareTo(priorVwap), current.close().compareTo(sessionVwap)),
                    recentLow, recentHigh);
        }
        if (contiguous(history, 13)) {
            var channel = history.subList(size - 13, size - 1);
            BigDecimal low = channel.stream().map(Candle::low).min(BigDecimal::compareTo).orElseThrow();
            BigDecimal high = channel.stream().map(Candle::high).max(BigDecimal::compareTo).orElseThrow();
            addCross(candidates, StrategyVariant.DONCHIAN_BREAKOUT, symbol, history, available,
                    outside(current.close(), low, high), recentLow, recentHigh);
        }
        if (contiguous(history, 16)) {
            BigDecimal priorRsi = rsi(history, size - 1);
            BigDecimal currentRsi = rsi(history, size);
            BigDecimal oversold = BigDecimal.valueOf(30);
            BigDecimal overbought = BigDecimal.valueOf(70);
            OrderSide recovery = priorRsi.compareTo(oversold) <= 0 && currentRsi.compareTo(oversold) > 0
                    ? OrderSide.BUY
                    : priorRsi.compareTo(overbought) >= 0 && currentRsi.compareTo(overbought) < 0
                            ? OrderSide.SELL : null;
            addCross(candidates, StrategyVariant.RSI_RECOVERY, symbol, history, available,
                    recovery, recentLow, recentHigh);
        }
        if (contiguous(history, 21)) {
            int first = size - 1;
            while (first > 0
                    && history.get(first - 1).timestamp().plus(BAR).isEqual(history.get(first).timestamp())) {
                first--;
            }
            var series = history.subList(first, size - 1);
            BigDecimal fast = ema(series, 9);
            BigDecimal slow = ema(series, 20);
            addCross(candidates, StrategyVariant.EMA_CROSSOVER, symbol, history, available,
                    crossing(fast.compareTo(slow),
                            emaStep(fast, current.close(), 9).compareTo(emaStep(slow, current.close(), 20))),
                    recentLow, recentHigh);
        }
    }

    private void addCross(
            List<Candidate> candidates, StrategyVariant variant, String symbol, List<Candle> history,
            OffsetDateTime available, OrderSide side, BigDecimal low, BigDecimal high) {
        if (side == null) return;
        Candle current = history.getLast();
        BigDecimal stop = side == OrderSide.BUY ? low : high;
        if (side == OrderSide.BUY ? current.close().compareTo(stop) <= 0
                : current.close().compareTo(stop) >= 0) return;
        candidates.add(candidate(variant, symbol, side, current, stop, null, null,
                BigDecimal.ZERO, history, available));
    }

    private boolean contiguous(List<Candle> history, int count) {
        if (history.size() < count) return false;
        Candle first = history.get(history.size() - count);
        return first.timestamp().plus(BAR.multipliedBy(count - 1)).isEqual(history.getLast().timestamp());
    }

    private OrderSide outside(BigDecimal price, BigDecimal low, BigDecimal high) {
        if (price.compareTo(high) > 0) return OrderSide.BUY;
        if (price.compareTo(low) < 0) return OrderSide.SELL;
        return null;
    }

    private OrderSide crossing(int before, int after) {
        if (before <= 0 && after > 0) return OrderSide.BUY;
        if (before >= 0 && after < 0) return OrderSide.SELL;
        return null;
    }

    private BigDecimal ema(List<Candle> history, int period) {
        BigDecimal average = history.subList(0, period).stream().map(Candle::close)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(period), 8, RoundingMode.HALF_UP);
        for (Candle candle : history.subList(period, history.size())) {
            average = emaStep(average, candle.close(), period);
        }
        return average;
    }

    private BigDecimal emaStep(BigDecimal average, BigDecimal close, int period) {
        return average.add(close.subtract(average).multiply(BigDecimal.TWO)
                .divide(BigDecimal.valueOf(period + 1L), 8, RoundingMode.HALF_UP));
    }

    private BigDecimal rsi(List<Candle> history, int end) {
        BigDecimal gains = BigDecimal.ZERO;
        BigDecimal losses = BigDecimal.ZERO;
        for (int i = end - 14; i < end; i++) {
            BigDecimal change = history.get(i).close().subtract(history.get(i - 1).close());
            gains = gains.add(change.max(BigDecimal.ZERO));
            losses = losses.subtract(change.min(BigDecimal.ZERO));
        }
        BigDecimal total = gains.add(losses);
        return total.signum() == 0 ? BigDecimal.valueOf(50)
                : gains.movePointRight(2).divide(total, 8, RoundingMode.HALF_UP);
    }

    private void addVwapPullback(
            List<Candidate> candidates,
            String symbol,
            List<Candle> history,
            BigDecimal currentVwap,
            BigDecimal recentRange,
            OffsetDateTime available) {
        int size = history.size();
        Candle prior = history.get(size - 4);
        Candle swing = history.get(size - 3);
        Candle pullback = history.get(size - 2);
        Candle confirmation = history.getLast();
        if (!prior.timestamp().plus(BAR).isEqual(swing.timestamp())
                || !swing.timestamp().plus(BAR).isEqual(pullback.timestamp())
                || !pullback.timestamp().plus(BAR).isEqual(confirmation.timestamp())
                || recentRange.signum() <= 0
                || swing.high().compareTo(prior.high()) <= 0
                || pullback.low().compareTo(prior.low()) <= 0
                || confirmation.close().compareTo(pullback.high()) <= 0
                || confirmation.close().compareTo(currentVwap) <= 0
                || confirmation.high().compareTo(swing.high()) >= 0
                || !within(confirmation.close(), pullback.high(), recentRange)) return;

        List<Candle> beforePullback = history.subList(0, size - 2);
        if (beforePullback.stream().noneMatch(candle -> candle.volume() > 0)) return;
        BigDecimal pullbackVwap = SignalEngine.sessionVwap(beforePullback);
        if (currentVwap.compareTo(pullbackVwap) <= 0
                || pullback.close().compareTo(pullbackVwap) < 0
                || !within(pullback.low(), pullbackVwap, recentRange.multiply(VWAP_TOLERANCE))) return;

        BigDecimal stop = pullback.low().subtract(recentRange.multiply(PULLBACK_STOP_BUFFER));
        if (stop.signum() <= 0) return;
        candidates.add(candidate(
                StrategyVariant.VWAP_PULLBACK, symbol, OrderSide.BUY, confirmation,
                stop, swing.high(), null, BigDecimal.ZERO, history, available));
    }

    private void addReversal(
            List<Candidate> candidates,
            String symbol,
            List<Candle> history,
            TradeSignal signal,
            OpeningRangeRetest.Evaluation retest,
            OffsetDateTime available) {
        Candle current = history.getLast();
        BigDecimal extreme = retest.setup().extreme();
        if (current.close().compareTo(signal.openingRangeLow()) <= 0
                || current.close().compareTo(signal.openingRangeHigh()) >= 0) return;

        var earlier = history.subList(0, history.size() - RETEST_BARS);
        if (earlier.size() < settings.scanner().getMinimumCandles()
                || earlier.stream().noneMatch(candle -> candle.volume() > 0)) return;
        BigDecimal previousVwap = scanner.evaluate(symbol, earlier).vwap();
        if (signal.vwap()
                        .subtract(previousVwap)
                        .abs()
                        .compareTo(retest.recentRange().multiply(new BigDecimal("0.5")))
                > 0) return;

        OrderSide side = retest.setup().side() == OrderSide.BUY ? OrderSide.SELL : OrderSide.BUY;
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
                        risk.multiply(BigDecimal.TWO),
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
}
