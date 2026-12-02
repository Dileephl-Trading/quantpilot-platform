package com.dileephl.marketscanner.dto;

import com.dileephl.marketscanner.entity.WatchlistEntryEntity;

import java.time.OffsetDateTime;
import java.util.UUID;

public record LiveWatchlistView(
        UUID id,
        long instrumentToken,
        String symbol,
        boolean enabled,
        OffsetDateTime addedAt,
        boolean autoManaged) {
    public static LiveWatchlistView from(WatchlistEntryEntity entry) {
        return new LiveWatchlistView(
                entry.getId(),
                entry.getInstrumentToken(),
                entry.getSymbol(),
                entry.isEnabled(),
                entry.getAddedAt(),
                entry.isAutoManaged());
    }
}
