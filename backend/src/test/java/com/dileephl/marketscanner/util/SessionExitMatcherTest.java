package com.dileephl.marketscanner.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.dileephl.marketscanner.dto.BrokerTrade;
import com.dileephl.marketscanner.model.OrderSide;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

class SessionExitMatcherTest {

    @Test
    void allocatesAClosingFillOnlyOnceAcrossExistingLots() {
        var now = OffsetDateTime.now();
        var manualEntry =
                new BrokerTrade(
                        "1", "manual", "SBIN", OrderSide.BUY, 1, BigDecimal.valueOf(995), now);
        var botEntry =
                new BrokerTrade(
                        "2",
                        "bot",
                        "SBIN",
                        OrderSide.BUY,
                        2,
                        BigDecimal.valueOf(1000),
                        now.plusSeconds(1));
        var squareOff =
                new BrokerTrade(
                        "3",
                        "close",
                        "SBIN",
                        OrderSide.SELL,
                        2,
                        BigDecimal.valueOf(1010),
                        now.plusSeconds(2));

        var matches =
                SessionExitMatcher.match(List.of(squareOff, botEntry, manualEntry, squareOff));
        assertEquals(
                List.of("manual", "bot"), matches.stream().map(m -> m.entry().orderId()).toList());
        assertEquals(
                List.of(1L, 1L), matches.stream().map(SessionExitMatcher.Match::quantity).toList());
    }
}
