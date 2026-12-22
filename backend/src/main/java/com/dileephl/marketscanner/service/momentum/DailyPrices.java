package com.dileephl.marketscanner.service.momentum;

import com.dileephl.marketscanner.service.SignalEngine.Candle;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Daily prices lined up on the benchmark's trading sessions. A session without a price is NaN. */
final class DailyPrices {
    private final List<LocalDate> sessions;
    private final Map<LocalDate, Integer> positions = new HashMap<>();
    private final Map<String, Series> stocks = new HashMap<>();

    DailyPrices(List<LocalDate> sessions) {
        this.sessions = List.copyOf(sessions);
        for (int i = 0; i < sessions.size(); i++) positions.put(sessions.get(i), i);
    }

    void add(String symbol, List<Candle> candles) {
        var series = new Series(sessions.size());
        for (Candle candle : candles) {
            Integer at = positions.get(candle.timestamp().toLocalDate());
            double open = candle.open().doubleValue();
            double close = candle.close().doubleValue();
            if (at == null || open <= 0 || close <= 0) continue;
            series.open[at] = open;
            series.close[at] = close;
            series.volume[at] = candle.volume();
        }
        stocks.put(symbol, series);
    }

    List<LocalDate> sessions() {
        return sessions;
    }

    int indexOf(LocalDate session) {
        return positions.getOrDefault(session, -1);
    }

    Set<String> symbols() {
        return stocks.keySet();
    }

    Series series(String symbol) {
        return stocks.get(symbol);
    }

    static final class Series {
        final double[] open;
        final double[] close;
        final long[] volume;

        private Series(int size) {
            open = new double[size];
            close = new double[size];
            volume = new long[size];
            Arrays.fill(open, Double.NaN);
            Arrays.fill(close, Double.NaN);
        }
    }
}
