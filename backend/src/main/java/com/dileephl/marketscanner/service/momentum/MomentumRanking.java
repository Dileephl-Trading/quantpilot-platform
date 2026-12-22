package com.dileephl.marketscanner.service.momentum;

import com.dileephl.marketscanner.service.momentum.DailyPrices.Series;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Ranks the most traded stocks by their past-year return, leaving out the latest month, divided by
 * recent volatility.
 */
final class MomentumRanking {
    static final int LOOKBACK = 252;
    private static final int SKIP = 21;
    private static final int RECENT = 60;
    private static final int MIN_RECENT = 40;
    private static final int UNIVERSE = 200;
    private static final int MAX_GAP = 10;
    private static final int JUMP_WINDOW = 260;
    private static final double MAX_DAILY_MOVE = 0.45;
    private static final double MIN_VOLATILITY = 0.004;
    private static final double MIN_PRICE = 20;

    private MomentumRanking() {}

    /** Uses prices up to and including {@code last}, never later ones. Best stock first. */
    static List<String> rank(DailyPrices prices, int last) {
        if (last < LOOKBACK) return List.of();
        List<Candidate> candidates = new ArrayList<>();
        for (String symbol : prices.symbols()) {
            Candidate candidate = measure(symbol, prices.series(symbol), last);
            if (candidate != null) candidates.add(candidate);
        }
        return candidates.stream()
                .sorted(
                        Comparator.comparingDouble(Candidate::turnover)
                                .reversed()
                                .thenComparing(Candidate::symbol))
                .limit(UNIVERSE)
                .filter(Candidate::usable)
                .sorted(
                        Comparator.comparingDouble(Candidate::score)
                                .reversed()
                                .thenComparing(Candidate::symbol))
                .map(Candidate::symbol)
                .toList();
    }

    private static Candidate measure(String symbol, Series series, int last) {
        double[] close = fillGaps(series.close, last);
        double[] turnover = new double[RECENT];
        double[] returns = new double[RECENT];
        int traded = 0;
        int moves = 0;
        for (int i = last - RECENT + 1; i <= last; i++) {
            if (!Double.isNaN(series.close[i])) {
                turnover[traded++] = series.close[i] * series.volume[i];
            }
            double move = close[i] / close[i - 1] - 1;
            if (!Double.isNaN(move)) returns[moves++] = move;
        }
        if (traded < MIN_RECENT || moves < MIN_RECENT) return null;
        double volatility = deviation(returns, moves);
        // Near-constant prices are cash-like funds, not stocks.
        if (volatility <= MIN_VOLATILITY) return null;

        // An unexplained jump usually means the price history was not adjusted for a split.
        boolean steady = true;
        for (int i = Math.max(1, last - JUMP_WINDOW + 1); i <= last && steady; i++) {
            steady = !(Math.abs(close[i] / close[i - 1] - 1) > MAX_DAILY_MOVE);
        }
        double score = (close[last - SKIP] / close[last - LOOKBACK] - 1) / volatility;
        boolean usable = steady && !Double.isNaN(score) && close[last] > MIN_PRICE;
        return new Candidate(symbol, median(turnover, traded), score, usable);
    }

    private static double[] fillGaps(double[] close, int last) {
        double[] filled = Arrays.copyOf(close, last + 1);
        int gap = 0;
        for (int i = 1; i <= last; i++) {
            if (!Double.isNaN(filled[i])) gap = 0;
            else if (++gap <= MAX_GAP) filled[i] = filled[i - 1];
        }
        return filled;
    }

    private static double median(double[] values, int size) {
        double[] sorted = Arrays.copyOf(values, size);
        Arrays.sort(sorted);
        return (sorted[(size - 1) / 2] + sorted[size / 2]) / 2;
    }

    private static double deviation(double[] values, int size) {
        double mean = Arrays.stream(values, 0, size).average().orElse(0);
        double squares =
                Arrays.stream(values, 0, size).map(v -> (v - mean) * (v - mean)).sum();
        return Math.sqrt(squares / (size - 1));
    }

    private record Candidate(String symbol, double turnover, double score, boolean usable) {}
}
