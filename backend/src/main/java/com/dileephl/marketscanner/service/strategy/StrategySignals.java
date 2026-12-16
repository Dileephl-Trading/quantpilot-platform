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
