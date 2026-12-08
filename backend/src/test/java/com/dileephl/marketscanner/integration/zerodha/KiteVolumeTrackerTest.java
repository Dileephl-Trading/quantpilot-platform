package com.dileephl.marketscanner.integration.zerodha;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;

class KiteVolumeTrackerTest {
    @Test
    void derivesPerTokenDeltasWithoutCountingQuoteOnlyUpdatesOrPriorSessionVolume() {
        var tracker = new KiteVolumeTracker();
        var time = OffsetDateTime.parse("2026-12-07T10:20:00+05:30");

        assertThat(tracker.accept(1, time, 120_000))
                .isEqualTo(new KiteVolumeTracker.Update(0, true));
        assertThat(tracker.accept(2, time, 400)).isEqualTo(new KiteVolumeTracker.Update(0, true));
        assertThat(tracker.accept(1, time, 120_050))
                .isEqualTo(new KiteVolumeTracker.Update(50, false));
        assertThat(tracker.accept(1, time, 120_050))
                .isEqualTo(new KiteVolumeTracker.Update(0, false));
        assertThat(tracker.accept(1, time, 120_100))
                .isEqualTo(new KiteVolumeTracker.Update(50, false));
        assertThat(tracker.accept(1, time.minusSeconds(1), 120_110)).isNull();
        assertThat(tracker.accept(1, time.plusSeconds(1), 120_090)).isNull();
        assertThat(tracker.accept(1, time.plusSeconds(2), 120_120).quantity()).isEqualTo(20);
        assertThat(tracker.accept(1, time.plusDays(1), 10))
                .isEqualTo(new KiteVolumeTracker.Update(0, true));
        assertThat(tracker.accept(2, time, 401).quantity()).isEqualTo(1);
        assertThat(new KiteVolumeTracker().accept(1, time, 900_000).quantity()).isZero();
    }
}
