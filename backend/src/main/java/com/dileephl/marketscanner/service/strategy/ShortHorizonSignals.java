package com.dileephl.marketscanner.service.strategy;

import static com.dileephl.marketscanner.service.strategy.StrategyResearchParameters.BAR;

import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.marketdata.SectorClassifier;
import com.dileephl.marketscanner.service.strategy.StrategySignals.Candidate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

final class ShortHorizonSignals {
    private static final int MINIMUM_WATCHLIST_BARS = 5;
    private static final int VOLUME_SESSIONS = 14;
    private static final BigDecimal MINIMUM_TREND = new BigDecimal("0.005");
    private static final BigDecimal MINIMUM_TREND_EXCESS = new BigDecimal("0.003");
    private static final BigDecimal TREND_VOLUME_MULTIPLIER = new BigDecimal("1.5");
    private static final BigDecimal MINIMUM_SHOCK = new BigDecimal("0.01");
    private static final BigDecimal MINIMUM_SHOCK_EXCESS = new BigDecimal("0.0075");
    private static final BigDecimal MINIMUM_RETRACEMENT = new BigDecimal("0.20");

    private final TimeMatchedVolume volume;
    private List<ComparedMove> previousShocks = List.of();
    private OffsetDateTime previousDecision;

    ShortHorizonSignals(TimeMatchedVolume volume) {
        this.volume = volume;
    }

    List<Candidate> evaluate(
            Map<String, Candle> bars, Map<String, List<Candle>> histories, OffsetDateTime availableAt) {
        var candidates = new ArrayList<Candidate>();
        if (previousDecision != null && previousDecision.plus(BAR).isEqual(availableAt)) {
            for (ComparedMove shock : previousShocks) {
                Candle confirmation = bars.get(shock.move().symbol());
                if (confirmation != null) addReversal(candidates, shock, confirmation, availableAt);
            }
        }

        var moves = new ArrayList<Move>();
        for (String symbol : bars.keySet()) {
            var history = histories.get(symbol);
            if (history.size() < 3) continue;
            var window = history.subList(history.size() - 3, history.size());
            Candle first = window.getFirst();
            Candle last = window.getLast();
            if (!last.timestamp().plus(BAR).isEqual(availableAt)
                    || !first.timestamp().plus(BAR).isEqual(window.get(1).timestamp())
                    || !window.get(1).timestamp().plus(BAR).isEqual(last.timestamp())
                    || window.stream().anyMatch(candle -> candle.volume() <= 0)) continue;
            BigDecimal low = window.stream().map(Candle::low).min(BigDecimal::compareTo).orElseThrow();
            BigDecimal high = window.stream().map(Candle::high).max(BigDecimal::compareTo).orElseThrow();
            BigDecimal change = last.close().divide(first.open(), 10, RoundingMode.HALF_UP)
                    .subtract(BigDecimal.ONE);
            moves.add(new Move(symbol, last, first.open(), low, high, change));
        }

        previousDecision = availableAt;
        previousShocks = List.of();
        if (moves.size() < MINIMUM_WATCHLIST_BARS) return candidates;
        BigDecimal median = medianReturn(moves);
        List<ComparedMove> ranked = moves.stream()
                .map(move -> new ComparedMove(move, move.change().subtract(median)))
                .sorted(Comparator.comparing((ComparedMove move) -> move.excess().abs())
                        .reversed().thenComparing(move -> move.move().symbol()))
                .toList();
        previousShocks = ranked.stream()
                .filter(move -> aligns(move, MINIMUM_SHOCK, MINIMUM_SHOCK_EXCESS))
                .toList();
        for (ComparedMove move : ranked) addContinuation(candidates, move, availableAt);
        return candidates;
    }

    private void addContinuation(List<Candidate> candidates, ComparedMove compared, OffsetDateTime availableAt) {
        if (!aligns(compared, MINIMUM_TREND, MINIMUM_TREND_EXCESS)) return;
        Move move = compared.move();
        int direction = move.change().signum();
        if (move.last().close().compareTo(move.last().open()) != direction) return;

        BigDecimal averageVolume = volume.average(move.symbol(), move.last(), VOLUME_SESSIONS);
        BigDecimal barVolume = BigDecimal.valueOf(move.last().volume());
        if (averageVolume.signum() <= 0
                || barVolume.compareTo(averageVolume.multiply(TREND_VOLUME_MULTIPLIER)) < 0) return;
        BigDecimal ratio = barVolume.divide(averageVolume, 8, RoundingMode.HALF_UP);
        candidates.add(candidate(StrategyVariant.RELATIVE_STRENGTH_CONTINUATION, compared, availableAt,
                direction > 0 ? OrderSide.BUY : OrderSide.SELL, move.last().close(),
                direction > 0 ? move.low() : move.high(), null, ratio));
    }

    private void addReversal(List<Candidate> candidates, ComparedMove compared, Candle confirmation,
            OffsetDateTime availableAt) {
        if (confirmation.volume() <= 0 || !confirmation.timestamp().plus(BAR).isEqual(availableAt)) return;
        Move shock = compared.move();
        boolean longSide = shock.change().signum() < 0;
        BigDecimal last = shock.last().close();
        BigDecimal excursion = last.subtract(shock.origin()).abs();
        BigDecimal recovered = longSide ? confirmation.close().subtract(last)
                : last.subtract(confirmation.close());
        BigDecimal midpoint = shock.origin().add(last).divide(BigDecimal.TWO);
        boolean targetAlreadyReached = longSide ? confirmation.high().compareTo(midpoint) >= 0
                : confirmation.low().compareTo(midpoint) <= 0;
        if (targetAlreadyReached || recovered.compareTo(excursion.multiply(MINIMUM_RETRACEMENT)) < 0) return;
        candidates.add(candidate(StrategyVariant.PRICE_SHOCK_REVERSAL, compared, availableAt,
                longSide ? OrderSide.BUY : OrderSide.SELL, confirmation.close(),
                longSide ? shock.low().min(confirmation.low()) : shock.high().max(confirmation.high()),
                midpoint, BigDecimal.ZERO));
    }

    private static boolean aligns(ComparedMove move, BigDecimal minimumReturn, BigDecimal minimumExcess) {
        return move.move().change().signum() == move.excess().signum()
                && move.move().change().abs().compareTo(minimumReturn) >= 0
                && move.excess().abs().compareTo(minimumExcess) >= 0;
    }

    private static BigDecimal medianReturn(List<Move> moves) {
        List<BigDecimal> sorted = moves.stream().map(Move::change).sorted().toList();
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 0
                ? sorted.get(middle - 1).add(sorted.get(middle)).divide(BigDecimal.TWO)
                : sorted.get(middle);
    }

    private static Candidate candidate(StrategyVariant variant, ComparedMove compared,
            OffsetDateTime availableAt, OrderSide side, BigDecimal referencePrice, BigDecimal stop,
            BigDecimal target, BigDecimal volumeRatio) {
        String symbol = compared.move().symbol();
        return new Candidate(variant, symbol, SectorClassifier.classify(symbol), side, availableAt,
                referencePrice, stop, target, null, volumeRatio, compared.excess());
    }

    private record Move(String symbol, Candle last, BigDecimal origin, BigDecimal low, BigDecimal high,
            BigDecimal change) {}

    private record ComparedMove(Move move, BigDecimal excess) {}
}
