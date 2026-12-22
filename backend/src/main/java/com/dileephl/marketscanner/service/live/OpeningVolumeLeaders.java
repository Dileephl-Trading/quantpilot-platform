package com.dileephl.marketscanner.service.live;

import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.live.ManualPullbackRules.Setup;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Picks the stocks whose first five minutes traded the most against their own recent openings. */
final class OpeningVolumeLeaders {
    static final int SESSIONS = 14;
    static final int LIMIT = 5;

    private OpeningVolumeLeaders() {}

    record Leader(long token, double volumeRatio, Setup setup) {}

    /**
     * @param history completed five-minute candles by instrument, covering today and earlier sessions
     * @return leaders that have a tradable setup, which can be fewer than {@link #LIMIT}
     */
    static List<Leader> rank(Map<Long, List<Candle>> history, LocalDate today, LocalTime open) {
        return history.entrySet().stream()
                .map(entry -> leader(entry.getKey(), entry.getValue(), today, open))
                .filter(leader -> leader != null)
                .sorted(Comparator.comparingDouble(Leader::volumeRatio).reversed()
                        .thenComparingLong(Leader::token))
                .limit(LIMIT)
                .filter(leader -> leader.setup() != null)
                .toList();
    }

    private static Leader leader(long token, List<Candle> candles, LocalDate today, LocalTime open) {
        TreeMap<LocalDate, Candle> openings = candles.stream()
                .filter(candle -> candle.timestamp().toLocalTime().equals(open) && candle.volume() > 0)
                .collect(Collectors.toMap(candle -> candle.timestamp().toLocalDate(), candle -> candle,
                        (first, second) -> second, TreeMap::new));
        Candle opening = openings.get(today);
        var earlier = openings.headMap(today, false).descendingMap().values();
        if (opening == null || opening.close().compareTo(opening.open()) == 0 || earlier.size() < SESSIONS) {
            return null;
        }
        double usual = earlier.stream().limit(SESSIONS).mapToLong(Candle::volume).average().orElseThrow();
        return new Leader(token, opening.volume() / usual, ManualPullbackRules.openingBreakout(opening));
    }
}
