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
import java.util.Map;

final class OpeningRangeBreakout {
    private static final int VOLUME_SESSIONS = 14;
    private static final int RANKED_SYMBOLS = 5;

    private OpeningRangeBreakout() {}

    static void queue(
            Map<String, Candle> openingBars,
            OffsetDateTime availableAt,
            TimeMatchedVolume volume,
            StrategyBook unranked,
            StrategyBook ranked) {
        var setups = new ArrayList<Setup>();
        openingBars.forEach((symbol, candle) -> {
            int direction = candle.close().compareTo(candle.open());
            if (direction == 0 || candle.volume() <= 0) return;
            BigDecimal priorVolume = volume.average(symbol, candle, VOLUME_SESSIONS);
            if (priorVolume.signum() <= 0) return;
            var ratio = BigDecimal.valueOf(candle.volume())
                    .divide(priorVolume, 8, RoundingMode.HALF_UP);
            var setup = new Setup(symbol, candle, direction > 0 ? OrderSide.BUY : OrderSide.SELL, ratio);
            unranked.offer(setup.candidate(StrategyVariant.FIVE_MINUTE_OPENING_BREAKOUT, availableAt), availableAt);
            setups.add(setup);
        });
        setups.stream()
                .sorted(Comparator.comparing(Setup::volumeRatio).reversed().thenComparing(Setup::symbol))
                .limit(RANKED_SYMBOLS)
                .forEach(setup -> ranked.offer(
                        setup.candidate(StrategyVariant.OPENING_VOLUME_RANKED_BREAKOUT, availableAt), availableAt));
    }

    private record Setup(String symbol, Candle candle, OrderSide side, BigDecimal volumeRatio) {
        Candidate candidate(StrategyVariant variant, OffsetDateTime time) {
            boolean longSide = side == OrderSide.BUY;
            return new Candidate(variant, symbol, SectorClassifier.classify(symbol), side, time,
                    longSide ? candle.high() : candle.low(), longSide ? candle.low() : candle.high(),
                    null, null, volumeRatio, BigDecimal.ZERO);
        }
    }
}
