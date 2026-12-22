package com.dileephl.marketscanner.service.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dileephl.marketscanner.dto.BrokerOrderRequest;
import com.dileephl.marketscanner.dto.BrokerOrderResponse;
import com.dileephl.marketscanner.dto.BrokerPosition;
import com.dileephl.marketscanner.entity.ExecutionRequestEntity;
import com.dileephl.marketscanner.integration.execution.OrderExecutionProvider;
import com.dileephl.marketscanner.model.BrokerOrderStatus;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.model.TradingMode;
import com.dileephl.marketscanner.model.TradingProfile;
import com.dileephl.marketscanner.repository.ExecutionRequestRepository;
import com.dileephl.marketscanner.service.TradingProfileService;
import com.dileephl.marketscanner.util.ExecutionPnlCalculator;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

class LiveOrderRiskServiceTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-17T12:00:00+05:30");

    private final TradingProfileService profiles = mock(TradingProfileService.class);
    private final ExecutionRequestRepository requests = mock(ExecutionRequestRepository.class);
    private final OrderExecutionProvider provider = mock(OrderExecutionProvider.class);
    private final LiveOrderRiskService risk = new LiveOrderRiskService(profiles, requests, provider);

    @BeforeEach
    void profile() {
        when(profiles.currentForRiskDecision())
                .thenReturn(
                        new TradingProfile(
                                TradingMode.LIVE, "KITE", "NSE", "CASH", "MIS",
                                new BigDecimal("200000"), new BigDecimal("1000"),
                                new BigDecimal("2000"), 10, 2, 0, false));
    }

    @Test
    void aWorkingEntryAndAPositionInAnotherSymbolUseTwoSlots() {
        var working = entry("INFY", BrokerOrderStatus.OPEN);
        when(requests.findByStatusIn(any())).thenReturn(List.of(working));
        when(provider.positions())
                .thenReturn(List.of(new BrokerPosition("SBIN", "NSE", "MIS", 1, null)));

        var check = risk.verify(order("TCS"), NOW);

        assertThat(check.occupiedPositionSlots()).isEqualTo(2);
        assertThat(check.reasons()).contains("Maximum live open positions has been reached");
    }

    @Test
    void aLossBeyondThePlannedStopUsesTheDailyReserve() {
        var closed = entry("ETERNAL", BrokerOrderStatus.COMPLETE);
        when(requests.findByCreatedAtGreaterThanEqualOrderByCreatedAtDesc(any()))
                .thenReturn(List.of(closed));
        assertThat(risk.verify(order("TCS"), NOW).allowed()).isTrue();

        closed.updateOutcome(
                new ExecutionPnlCalculator.Result(
                        10, BigDecimal.valueOf(1000), BigDecimal.valueOf(805),
                        BigDecimal.valueOf(-1950), NOW),
                null, "TRADE_FILLS", NOW);

        assertThat(risk.verify(order("TCS"), NOW).reasons())
                .contains("This entry would exceed the remaining live daily risk reserve");
    }

    private ExecutionRequestEntity entry(String symbol, BrokerOrderStatus status) {
        return ExecutionRequestEntity.from(
                symbol,
                order(symbol),
                new BrokerOrderResponse(
                        symbol, symbol, OrderSide.BUY, 10, 0, null, status, "", NOW.minusHours(1)));
    }

    private BrokerOrderRequest order(String symbol) {
        return new BrokerOrderRequest(
                symbol, OrderSide.BUY, 10, "LIMIT", BigDecimal.valueOf(1000), null,
                "MIS", "NSE", "DAY", BigDecimal.valueOf(990));
    }
}
