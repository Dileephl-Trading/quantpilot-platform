package com.dileephl.marketscanner.integration.zerodha;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;

/** Converts Kite's session volume counter into increments within one subscription. */
final class KiteVolumeTracker {
    private final Map<Long, Reading> readings = new HashMap<>();

    Update accept(long token, OffsetDateTime timestamp, long volume) {
        Reading previous = readings.get(token);
        if (previous == null
                || timestamp.toLocalDate().isAfter(previous.timestamp().toLocalDate())) {
            readings.put(token, new Reading(timestamp, volume));
            return new Update(0, true);
        }
        if (timestamp.isBefore(previous.timestamp()) || volume < previous.volume()) return null;
        readings.put(token, new Reading(timestamp, volume));
        return new Update(volume - previous.volume(), false);
    }

    record Update(long quantity, boolean baseline) {}

    private record Reading(OffsetDateTime timestamp, long volume) {}
}
