package com.dileephl.marketscanner.service.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dileephl.marketscanner.config.AutomatedExecutionProperties;
import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.config.LiveExecutionProperties;
import com.dileephl.marketscanner.dto.BrokerOrderRequest;
import com.dileephl.marketscanner.dto.BrokerOrderResponse;
import com.dileephl.marketscanner.dto.BrokerPosition;
import com.dileephl.marketscanner.entity.ExecutionRequestEntity;
import com.dileephl.marketscanner.integration.zerodha.KiteOrderExecutionProvider;
import com.dileephl.marketscanner.model.BrokerOrderStatus;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.model.TradingMode;
import com.dileephl.marketscanner.model.TradingProfile;
import com.dileephl.marketscanner.repository.ExecutionOrderEventRepository;
import com.dileephl.marketscanner.repository.ExecutionRequestRepository;
import com.dileephl.marketscanner.repository.ExecutionTradeRepository;
import com.dileephl.marketscanner.repository.MarketInstrumentRepository;
import com.dileephl.marketscanner.service.TradingProfileService;
import com.dileephl.marketscanner.service.audit.AuditTrailService;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

class BrokerSubmissionRecoveryTest {

    private final KiteOrderExecutionProvider kite = mock(KiteOrderExecutionProvider.class);
    private final ExecutionRequestRepository requests = mock(ExecutionRequestRepository.class);
    private final BrokerSubmissionStore submissions = mock(BrokerSubmissionStore.class);

    @Test
    void recoversTimedOutStopEvenWhenFirstLookupMissesAndServiceRestarts() {
        BrokerOrderRequest stop =
                new BrokerOrderRequest(
                        "ICICIBANK",
                        OrderSide.BUY,
                        6,
                        "SL-M",
                        null,
                        BigDecimal.valueOf(1005),
                        "MIS",
                        "NSE",
                        "DAY",
                        BigDecimal.valueOf(1005));

        when(kite.place(eq(stop), anyString())).thenThrow(new IllegalStateException("timeout"));
        BrokerOrderResponse result = service().placeProtective("PROTECTIVE-ENTRY1", stop, "ENTRY1");

        var ordered = inOrder(submissions, kite);
        var reserved = ArgumentCaptor.forClass(ExecutionRequestEntity.class);
        ordered.verify(submissions).reserve(reserved.capture());
        ExecutionRequestEntity tracked = reserved.getValue();
        String tag = tracked.brokerTag();
        ordered.verify(kite).place(stop, tag);

        assertTrue(tag.matches("[a-zA-Z0-9]{20}"));
        assertNull(result.orderId());
        assertEquals(BrokerOrderStatus.UNKNOWN, result.status());

        BrokerOrderExecutionService restarted = service();
        when(requests.findByIdempotencyKey("PROTECTIVE-ENTRY1")).thenReturn(Optional.of(tracked));
        assertNull(restarted.placeProtective("PROTECTIVE-ENTRY1", stop, "ENTRY1").orderId());

        BrokerOrderResponse found =
                new BrokerOrderResponse(
                        "EXIT1",
                        "ICICIBANK",
                        OrderSide.BUY,
                        6,
                        6,
                        BigDecimal.valueOf(1007),
                        BrokerOrderStatus.COMPLETE,
                        "",
                        OffsetDateTime.now());
        when(submissions.pending()).thenReturn(List.of(tracked));
        when(kite.ordersByTag(Set.of(tag))).thenReturn(Map.of(), Map.of(tag, List.of(found)));

        restarted.reconcileTrackedOrders();
        verify(submissions, never()).confirm(anyString(), any());
        restarted.reconcileTrackedOrders();
        verify(submissions).confirm(tag, found);
        verify(kite).place(any(BrokerOrderRequest.class), anyString());
        verify(kite, never()).positions();
    }

    @Test
    void squareOffRetrySkipsSymbolWhoseMarketBuyTimedOut() {
        when(kite.positions())
                .thenReturn(List.of(new BrokerPosition("ICICIBANK", "NSE", "MIS", -6, null)));
        when(requests.existsBySymbolAndStatusIn(eq("ICICIBANK"), any())).thenReturn(false, true);
        when(kite.place(any(BrokerOrderRequest.class), anyString()))
                .thenThrow(new IllegalStateException("timeout"));

        BrokerOrderExecutionService service = service();
        assertThrows(IllegalStateException.class, service::squareOffPositionsForSafety);
        assertThrows(IllegalStateException.class, service::squareOffPositionsForSafety);

        var sent = ArgumentCaptor.forClass(BrokerOrderRequest.class);
        verify(kite).place(sent.capture(), anyString());
        assertEquals("MARKET", sent.getValue().orderType());
        assertEquals(OrderSide.BUY, sent.getValue().side());
        assertEquals(6, sent.getValue().quantity());
    }

    private BrokerOrderExecutionService service() {
        TradingProfileService profiles = mock(TradingProfileService.class);
        TradingProfile profile = mock(TradingProfile.class);
        when(profiles.current()).thenReturn(profile);
        when(profile.mode()).thenReturn(TradingMode.LIVE);
        KiteConnectProperties properties = new KiteConnectProperties();
        properties.setOrderRoutingEnabled(true);
        return new BrokerOrderExecutionService(
                profiles,
                mock(ExecutionPreviewService.class),
                kite,
                mock(SafetyService.class),
                requests,
                mock(ExecutionOrderEventRepository.class),
                mock(AuditTrailService.class),
                mock(LiveOrderRiskService.class),
                properties,
                new LiveExecutionProperties(),
                new AutomatedExecutionProperties(),
                mock(MarketInstrumentRepository.class),
                mock(ExecutionTradeRepository.class),
                submissions);
    }
}
