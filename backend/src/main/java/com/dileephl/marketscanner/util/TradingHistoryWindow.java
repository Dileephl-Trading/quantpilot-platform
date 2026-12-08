package com.dileephl.marketscanner.util;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

public record TradingHistoryWindow(OffsetDateTime start, OffsetDateTime end) {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    public static TradingHistoryWindow of(LocalDate date, int days) {
        LocalDate today = LocalDate.now(IST);
        LocalDate earliest = today.minusDays(6);
        if (date != null && (date.isBefore(earliest) || date.isAfter(today))) {
            throw new IllegalArgumentException(
                    "Select a date within the last seven IST calendar days");
        }
        LocalDate first = date == null ? today.minusDays(Math.clamp(days, 1, 7) - 1) : date;
        LocalDate last = date == null ? today : date;
        return new TradingHistoryWindow(
                first.atStartOfDay(IST).toOffsetDateTime(),
                last.plusDays(1).atStartOfDay(IST).toOffsetDateTime());
    }

    public boolean contains(OffsetDateTime timestamp) {
        return !timestamp.isBefore(start) && timestamp.isBefore(end);
    }
}
