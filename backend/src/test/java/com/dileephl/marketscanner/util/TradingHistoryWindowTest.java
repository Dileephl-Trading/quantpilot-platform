package com.dileephl.marketscanner.util;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.dileephl.marketscanner.entity.AutomationSafetyStateEntity;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;

class TradingHistoryWindowTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Test
    void historyIncludesSevenCalendarDatesAndExcludesTheNextMidnight() {
        LocalDate today = LocalDate.now(IST);
        var window = TradingHistoryWindow.of(null, 99);
        assertTrue(window.contains(today.minusDays(6).atStartOfDay(IST).toOffsetDateTime()));
        assertFalse(window.contains(today.minusDays(7).atStartOfDay(IST).toOffsetDateTime()));
        assertFalse(window.contains(today.plusDays(1).atStartOfDay(IST).toOffsetDateTime()));
        assertThrows(
                IllegalArgumentException.class,
                () -> TradingHistoryWindow.of(today.minusDays(7), 7));
    }

    @Test
    void priorDateFlagRemainsRecordedWithoutBlockingTheNewIstDate() {
        var state = AutomationSafetyStateEntity.initial();
        state.markUncertain("broker incident");
        var update = state.updatedAt();
        assertTrue(state.uncertainForTradingDate(update));
        assertFalse(
                state.uncertainForTradingDate(
                        update.atZoneSameInstant(IST)
                                .toLocalDate()
                                .plusDays(1)
                                .atStartOfDay(IST)
                                .toOffsetDateTime()));
        assertTrue(state.uncertainBrokerState());
    }
}
