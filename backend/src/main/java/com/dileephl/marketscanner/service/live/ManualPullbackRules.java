package com.dileephl.marketscanner.service.live;

import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.util.IntradayTradeEconomics;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.List;

final class ManualPullbackRules {
    private static final BigDecimal TWO = BigDecimal.TWO;
    private static final BigDecimal THREE = BigDecimal.valueOf(3);
    private static final BigDecimal FOUR = BigDecimal.valueOf(4);

    enum Strategy {
        INTRADAY_PULLBACK("5m", "0.001"),
        SWING_PULLBACK("Daily", "0.0015"),
        CONFIRMED_RETEST("5m", "0.001"),
        OPENING_VOLUME_BREAKOUT("5m", "0.001");

        final String timeframe;
        final BigDecimal costPerSide;

        Strategy(String timeframe, String costPerSide) {
            this.timeframe = timeframe;
            this.costPerSide = new BigDecimal(costPerSide);
        }
    }

    private ManualPullbackRules() {}

    static Setup evaluate(List<Candle> history, Strategy strategy) {
        if (history.size() < 9) return null;
        var bars = history.subList(history.size() - 9, history.size());
        for (int i = 0; i < bars.size(); i++) {
            var candle = bars.get(i);
            if (candle.volume() <= 0 || candle.low().signum() <= 0) return null;
            if (i > 0 && strategy == Strategy.INTRADAY_PULLBACK
                    && !bars.get(i - 1).timestamp().plusMinutes(5).isEqual(candle.timestamp())) return null;
        }

        Range early = Range.of(bars.subList(0, 3));
        Range trend = Range.of(bars.subList(3, 6));
        Range pullback = Range.of(bars.subList(6, 8));
        Candle confirmation = bars.getLast();
        boolean up = trend.high().compareTo(early.high()) > 0 && trend.low().compareTo(early.low()) > 0;
        boolean down = trend.high().compareTo(early.high()) < 0 && trend.low().compareTo(early.low()) < 0;
        boolean longEntry = up && pullback.low().compareTo(trend.low()) >= 0
                && pullback.high().compareTo(trend.high()) < 0
                && bars.get(7).close().compareTo(bars.get(5).close()) < 0
                && confirmation.low().compareTo(pullback.low()) >= 0
                && confirmation.close().compareTo(pullback.high()) > 0
                && confirmation.high().compareTo(trend.high()) < 0;
        if (longEntry) {
            return setup(strategy, OrderSide.BUY, confirmation, pullback.high(), pullback.low(), trend.high());
        }
        boolean shortEntry = strategy == Strategy.INTRADAY_PULLBACK && down
                && pullback.high().compareTo(trend.high()) <= 0 && pullback.low().compareTo(trend.low()) > 0
                && bars.get(7).close().compareTo(bars.get(5).close()) > 0
                && confirmation.high().compareTo(pullback.high()) <= 0
                && confirmation.close().compareTo(pullback.low()) < 0
                && confirmation.low().compareTo(trend.low()) > 0;
        return shortEntry
                ? setup(strategy, OrderSide.SELL, confirmation, pullback.low(), pullback.high(), trend.low())
                : null;
    }

    /** Prices a confirmed opening-range retest: stop at the breakout level, target twice the risk. */
    static Setup confirmedRetest(OrderSide side, OffsetDateTime candleStart, BigDecimal close, BigDecimal level) {
        BigDecimal risk = close.subtract(level);
        BigDecimal target = close.add(risk.multiply(TWO));
        long quantity = SuggestionOutcome.quantity(close);
        if (risk.signum() == 0 || target.signum() <= 0
                || IntradayTradeEconomics.entryBlock(close, level, target, side, quantity).isPresent()) return null;
        BigDecimal better = close.subtract(risk.divide(TWO));
        BigDecimal worse = close.add(risk.divide(FOUR));
        return new Setup(Strategy.CONFIRMED_RETEST, side, candleStart, better.min(worse), better.max(worse), level,
                target);
    }

    /** Follows the first five-minute candle: enter as price leaves it, stop at its other end, target twice the risk. */
    static Setup openingBreakout(Candle opening) {
        int direction = opening.close().compareTo(opening.open());
        if (direction == 0) return null;
        OrderSide side = direction > 0 ? OrderSide.BUY : OrderSide.SELL;
        BigDecimal trigger = direction > 0 ? opening.high() : opening.low();
        BigDecimal stop = direction > 0 ? opening.low() : opening.high();
        BigDecimal risk = trigger.subtract(stop);
        BigDecimal target = trigger.add(risk.multiply(TWO));
        if (target.signum() <= 0 || IntradayTradeEconomics.entryBlock(trigger, stop, target, side,
                SuggestionOutcome.quantity(trigger)).isPresent()) return null;
        BigDecimal worse = trigger.add(risk.divide(FOUR));
        return new Setup(Strategy.OPENING_VOLUME_BREAKOUT, side, opening.timestamp(), trigger.min(worse),
                trigger.max(worse), stop, target);
    }

    private static Setup setup(Strategy strategy, OrderSide side, Candle confirmation, BigDecimal trigger,
            BigDecimal stop, BigDecimal target) {
        BigDecimal cost = strategy.costPerSide;
        boolean longSide = side == OrderSide.BUY;
        var boundary = target.add(stop.multiply(TWO))
                .multiply(longSide ? BigDecimal.ONE.subtract(cost) : BigDecimal.ONE.add(cost))
                .divide(THREE.multiply(longSide ? BigDecimal.ONE.add(cost) : BigDecimal.ONE.subtract(cost)),
                        4, longSide ? RoundingMode.FLOOR : RoundingMode.CEILING);
        BigDecimal low = longSide ? trigger : boundary;
        BigDecimal high = longSide ? boundary : trigger;
        return low.compareTo(high) <= 0
                ? new Setup(strategy, side, confirmation.timestamp(), low, high, stop, target)
                : null;
    }

    record Setup(Strategy strategy, OrderSide side, OffsetDateTime candleStart,
            BigDecimal entryLow, BigDecimal entryHigh, BigDecimal stop, BigDecimal target) {
        boolean contains(BigDecimal price) {
            return price.compareTo(entryLow) >= 0 && price.compareTo(entryHigh) <= 0;
        }

        boolean invalidated(BigDecimal price) {
            return side == OrderSide.BUY ? price.compareTo(stop) <= 0 || price.compareTo(target) >= 0
                    : price.compareTo(stop) >= 0 || price.compareTo(target) <= 0;
        }

        BigDecimal rewardToRisk(BigDecimal price) {
            var netReward = price.subtract(target).abs().subtract(price.add(target).multiply(strategy.costPerSide));
            var netRisk = price.subtract(stop).abs().add(price.add(stop).multiply(strategy.costPerSide));
            return netReward.divide(netRisk, 2, RoundingMode.DOWN);
        }
    }

    private record Range(BigDecimal high, BigDecimal low) {
        static Range of(List<Candle> candles) {
            return new Range(candles.stream().map(Candle::high).max(BigDecimal::compareTo).orElseThrow(),
                    candles.stream().map(Candle::low).min(BigDecimal::compareTo).orElseThrow());
        }
    }
}
