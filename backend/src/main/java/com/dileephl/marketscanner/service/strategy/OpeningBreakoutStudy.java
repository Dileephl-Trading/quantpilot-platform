package com.dileephl.marketscanner.service.strategy;

import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.marketdata.SectorClassifier;
import com.dileephl.marketscanner.service.strategy.StrategySignals.Candidate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;

final class OpeningBreakoutStudy {
    private static final int LOOKBACK = 14;
    private static final int MAX_STOCKS = 20;
    private static final BigDecimal STOP_ATR_FRACTION = new BigDecimal("0.10");

    private final Map<String, NavigableMap<LocalDate, Candle>> daily = new HashMap<>();

    OpeningBreakoutStudy(ZoneId zone, Map<String, List<Candle>> history) {
        history.forEach(
                (symbol, candles) -> {
                    var sessions = new TreeMap<LocalDate, Candle>();
                    candles.forEach(candle -> sessions.put(
                            candle.timestamp().atZoneSameInstant(zone).toLocalDate(), candle));
                    daily.put(symbol, sessions);
                });
    }

    List<Candidate> candidates(Map<String, Candle> opening, TimeMatchedVolume volume) {
        return opening.entrySet().stream()
                .map(entry -> candidate(entry.getKey(), entry.getValue(), volume))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(Candidate::volumeRatio).reversed()
                        .thenComparing(Candidate::symbol))
                .limit(MAX_STOCKS)
                .toList();
    }

    private Candidate candidate(String symbol, Candle candle, TimeMatchedVolume volume) {
        int direction = candle.close().compareTo(candle.open());
        if (direction == 0 || candle.volume() <= 0) return null;
        BigDecimal averageVolume = volume.openingAverage(symbol, candle, LOOKBACK);
        BigDecimal actualVolume = BigDecimal.valueOf(candle.volume());
        if (averageVolume.signum() <= 0 || actualVolume.compareTo(averageVolume) < 0) return null;

        BigDecimal stopDistance = dailyAtr(symbol, candle.timestamp().toLocalDate())
                .multiply(STOP_ATR_FRACTION);
        if (stopDistance.signum() <= 0) return null;
        OrderSide side = direction > 0 ? OrderSide.BUY : OrderSide.SELL;
        BigDecimal trigger = direction > 0 ? candle.high() : candle.low();
        BigDecimal stop = direction > 0
                ? trigger.subtract(stopDistance)
                : trigger.add(stopDistance);
        if (stop.signum() <= 0) return null;
        return new Candidate(
                StrategyVariant.FIVE_MINUTE_OPENING_BREAKOUT,
                symbol,
                SectorClassifier.classify(symbol),
                side,
                candle.timestamp().plus(StrategyResearchParameters.BAR),
                trigger,
                stop,
                null,
                null,
                actualVolume.divide(averageVolume, 8, RoundingMode.HALF_UP),
                BigDecimal.ZERO);
    }

    private BigDecimal dailyAtr(String symbol, LocalDate date) {
        var sessions = daily.get(symbol);
        if (sessions == null) return BigDecimal.ZERO;
        var preceding = sessions.headMap(date, false).descendingMap().values().stream()
                .limit(LOOKBACK + 1)
                .toList();
        if (preceding.size() <= LOOKBACK) return BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;
        for (int index = 0; index < LOOKBACK; index++) {
            var candle = preceding.get(index);
            BigDecimal previousClose = preceding.get(index + 1).close();
            total = total.add(candle.high().max(previousClose)
                    .subtract(candle.low().min(previousClose)));
        }
        return total.divide(BigDecimal.valueOf(LOOKBACK), 8, RoundingMode.HALF_UP);
    }
}
