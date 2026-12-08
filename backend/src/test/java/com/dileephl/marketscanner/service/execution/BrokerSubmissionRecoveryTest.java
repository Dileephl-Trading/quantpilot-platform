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
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

class BrokerSubmissionRecoveryTest {

    private final KiteOrderExecutionProvider kite = mock(KiteOrderExecutionProvider.class);
    private final ExecutionRequestRepository requests = mock(ExecutionRequestRepository.class);
    private final BrokerSubmissionStore submissions = mock(BrokerSubmissionStore.class);

    private final AuditTrailService audit = mock(AuditTrailService.class);
    private final SafetyService safety = mock(SafetyService.class);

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
        when(kite.orderBookSnapshot())
                .thenReturn(
                        new KiteOrderExecutionProvider.OrderBookSnapshot(Map.of(), Map.of()),
                        new KiteOrderExecutionProvider.OrderBookSnapshot(
                                Map.of("EXIT1", found), Map.of(tag, List.of(found))));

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

    @Test
    void missingBrokerStatusForOneOrderDoesNotHideTheNextFill() {
        BrokerOrderRequest request =
                new BrokerOrderRequest(
                        "SBIN",
                        OrderSide.BUY,
                        2,
                        "LIMIT",
                        BigDecimal.valueOf(1000),
                        null,
                        "MIS",
                        "NSE",
                        "DAY",
                        BigDecimal.valueOf(995));
        OffsetDateTime now = OffsetDateTime.now();
        BrokerOrderResponse pending =
                new BrokerOrderResponse(
                        "first",
                        "SBIN",
                        OrderSide.BUY,
                        2,
                        0,
                        null,
                        BrokerOrderStatus.OPEN,
                        "",
                        now);
        ExecutionRequestEntity first = ExecutionRequestEntity.from("first", request, pending);
        BrokerOrderResponse secondPending =
                new BrokerOrderResponse(
                        "second",
                        "SBIN",
                        OrderSide.BUY,
                        2,
                        0,
                        null,
                        BrokerOrderStatus.OPEN,
                        "",
                        now);
        ExecutionRequestEntity second =
                ExecutionRequestEntity.from("second", request, secondPending);
        BrokerOrderResponse fill =
                new BrokerOrderResponse(
                        "second",
                        "SBIN",
                        OrderSide.BUY,
                        2,
                        2,
                        BigDecimal.valueOf(1000),
                        BrokerOrderStatus.COMPLETE,
                        "",
                        now);

        when(requests.findByStatusIn(any())).thenReturn(List.of(first, second));
        when(requests.findByOrderId("second")).thenReturn(Optional.of(second));
        when(kite.orderBookSnapshot())
                .thenReturn(
                        new KiteOrderExecutionProvider.OrderBookSnapshot(
                                Map.of("second", fill), Map.of()));

        assertEquals(List.of(fill), service().reconcileTrackedOrders());
        assertEquals(2, second.filledQuantity());
        verify(requests).save(second);
        verify(kite).orderBookSnapshot();
        verify(kite, never()).status(anyString());
    }

    @Test
    void rejectedStopBlocksOnlyItsSymbolAndRecordsOneIncidentUntilFlat() {
        var now = OffsetDateTime.now();
        var request =
                new BrokerOrderRequest(
                        "SBIN",
                        OrderSide.BUY,
                        2,
                        "LIMIT",
                        BigDecimal.valueOf(1000),
                        null,
                        "MIS",
                        "NSE",
                        "DAY",
                        BigDecimal.valueOf(995));
        var stopRequest =
                new BrokerOrderRequest(
                        "SBIN",
                        OrderSide.SELL,
                        2,
                        "SL-M",
                        null,
                        BigDecimal.valueOf(995),
                        "MIS",
                        "NSE",
                        "DAY",
                        BigDecimal.valueOf(995));
        var entryFill =
                new BrokerOrderResponse(
                        "entry",
                        "SBIN",
                        OrderSide.BUY,
                        2,
                        2,
                        BigDecimal.valueOf(1000),
                        BrokerOrderStatus.COMPLETE,
                        "",
                        now);
        var stopRejection =
                new BrokerOrderResponse(
                        "stop",
                        "SBIN",
                        OrderSide.SELL,
                        2,
                        0,
                        null,
                        BrokerOrderStatus.REJECTED,
                        "Invalid trigger",
                        now);
        var entry = ExecutionRequestEntity.from("entry-key", request, entryFill);
        var stop =
                ExecutionRequestEntity.fromProtective(
                        "stop-key", stopRequest, stopRejection, "entry");
        when(requests.findByProtectiveFalseAndStatusIn(any())).thenReturn(List.of(entry));
        when(requests.findByParentOrderIdAndExitRole("entry", "STOP"))
                .thenReturn(Optional.of(stop));
        when(requests.findByOrderId("entry")).thenReturn(Optional.of(entry));
        when(kite.orderBookSnapshot())
                .thenReturn(
                        new KiteOrderExecutionProvider.OrderBookSnapshot(
                                Map.of("entry", entryFill), Map.of()));
        when(kite.positions())
                .thenReturn(List.of(new BrokerPosition("SBIN", "NSE", "MIS", 2, null)));

        var service = service();
        service.reconcileTrackedOrders();
        service.reconcileTrackedOrders();
        assertTrue(entry.hasProtectionIncident());
        verify(audit)
                .record(
                        "PROTECTIVE_ORDER_FAILED",
                        "BROKER_ORDER",
                        "entry",
                        "exitRole=STOP, STOP order stop is REJECTED: Invalid trigger");
        verify(safety, never()).enable(anyString());

        when(kite.positions()).thenReturn(List.of());
        service.reconcileTrackedOrders();
        assertTrue(!entry.hasProtectionIncident());
    }

    private PlatformTransactionManager transactionManager() {
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any()))
                .thenAnswer(
                        invocation ->
                                new org.springframework.transaction.support
                                        .SimpleTransactionStatus());
        return manager;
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
                safety,
                requests,
                mock(ExecutionOrderEventRepository.class),
                audit,
                mock(LiveOrderRiskService.class),
                properties,
                new LiveExecutionProperties(),
                new AutomatedExecutionProperties(),
                mock(MarketInstrumentRepository.class),
                mock(ExecutionTradeRepository.class),
                submissions,
                transactionManager());
    }
}
