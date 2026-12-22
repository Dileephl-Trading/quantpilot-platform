package com.dileephl.marketscanner.service.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dileephl.marketscanner.config.AutomatedExecutionProperties;
import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.config.LiveExecutionProperties;
import com.dileephl.marketscanner.dto.BrokerOrderRequest;
import com.dileephl.marketscanner.dto.BrokerOrderResponse;
import com.dileephl.marketscanner.dto.BrokerPosition;
import com.dileephl.marketscanner.dto.BrokerTrade;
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
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.TradingProfileService;
import com.dileephl.marketscanner.service.audit.AuditTrailService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

class BrokerSubmissionRecoveryTest {

    private final KiteOrderExecutionProvider kite = mock(KiteOrderExecutionProvider.class);
    private final ExecutionRequestRepository requests = mock(ExecutionRequestRepository.class);
    private final BrokerSubmissionStore submissions = mock(BrokerSubmissionStore.class);

    private final AuditTrailService audit = mock(AuditTrailService.class);
    private final SafetyService safety = mock(SafetyService.class);
    private final MarketSessionService marketSessions = mock(MarketSessionService.class);

    @Test
    void orderHistoryReturnsTheFullIstDayTotalOnEveryPage() {
        var india = ZoneOffset.ofHoursMinutes(5, 30);
        var date = LocalDate.now(india).minusDays(1);
        var start = date.atStartOfDay().atOffset(india);
        var end = start.plusDays(1);
        var order = mphasisOrder("entry", BrokerOrderStatus.OPEN, 0, start.plusHours(10));
        var entry = ExecutionRequestEntity.from("entry", mphasisRequest("DAY"), order);
        var page = PageRequest.of(1, 1);
        when(requests
                        .findByProtectiveFalseAndCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtDescIdAsc(
                                start, end, page))
                .thenReturn(new PageImpl<>(List.of(entry), page, 3));
        when(requests.sumRealisedPnlForEntries(start, end)).thenReturn(new BigDecimal("8.50"));

        var result = service().trackedOrderHistoryPage(7, 1, 1, date);

        assertEquals(3, result.totalElements());
        assertEquals("entry", result.items().getFirst().orderId());
        assertNull(result.items().getFirst().realisedPnl());
        assertEquals(new BigDecimal("8.50"), result.totalRealisedPnl());
    }

    @Test
    void expiresAnOlderDayEntryAndProtectsAFillThatArrivesDuringCancellation() {
        var created = OffsetDateTime.now().minusMinutes(15);
        var open = mphasisOrder("entry", BrokerOrderStatus.OPEN, 0, created);
        var entry =
                ExecutionRequestEntity.from(
                        "AUTO-KITE-MPHASIS-" + created + "-WATCH_LONG",
                        mphasisRequest("DAY"),
                        open);
        var partial = mphasisOrder("entry", BrokerOrderStatus.CANCELLED, 1, OffsetDateTime.now());
        when(marketSessions.isOpen(any())).thenReturn(true);
        when(requests.findByStatusIn(any())).thenReturn(List.of(entry));
        when(requests.findByOrderId(entry.orderId())).thenReturn(Optional.of(entry));
        when(kite.orderBookSnapshot()).thenReturn(snapshot(open), snapshot(partial));
        when(submissions.confirm(anyString(), any())).thenAnswer(call -> call.getArgument(1));
        when(kite.place(any(), anyString()))
                .thenReturn(
                        new BrokerOrderResponse(
                                "stop",
                                "MPHASIS",
                                OrderSide.SELL,
                                1,
                                0,
                                null,
                                BrokerOrderStatus.PENDING,
                                "",
                                OffsetDateTime.now()),
                        new BrokerOrderResponse(
                                "target",
                                "MPHASIS",
                                OrderSide.SELL,
                                1,
                                0,
                                null,
                                BrokerOrderStatus.PENDING,
                                "",
                                OffsetDateTime.now()));

        var service = service();
        assertEquals(List.of(open), service.reconcileTrackedOrders());
        verify(kite).cancel("entry");
        assertEquals("OPEN", entry.status());

        service.reconcileTrackedOrders();
        assertEquals("CANCELLED", entry.status());
        assertEquals(1, entry.filledQuantity());
        var protectedQuantity = ArgumentCaptor.forClass(BrokerOrderRequest.class);
        verify(kite, times(2)).place(protectedQuantity.capture(), anyString());
        assertEquals(
                List.of("SL-M", "LIMIT"),
                protectedQuantity.getAllValues().stream()
                        .map(BrokerOrderRequest::orderType)
                        .toList());
        assertTrue(
                protectedQuantity.getAllValues().stream().allMatch(order -> order.quantity() == 1));
        verify(kite).cancel("entry");
    }

    @Test
    void skipsManualOrdersNativeExpiryAndRecentCancellationRequests() {
        var created = OffsetDateTime.now().minusMinutes(15);
        var fresh = OffsetDateTime.now().minusSeconds(10);
        var manual = mphasisOrder("manual", BrokerOrderStatus.OPEN, 0, created);
        var ttl = mphasisOrder("ttl", BrokerOrderStatus.OPEN, 0, created);
        var recentlyCancelled = mphasisOrder("recent", BrokerOrderStatus.OPEN, 0, created);
        var young = mphasisOrder("young", BrokerOrderStatus.OPEN, 0, fresh);
        var cancelPending = mphasisOrder("pending", BrokerOrderStatus.UNKNOWN, 0, created);
        var entries =
                List.of(
                        ExecutionRequestEntity.from("manual-order", mphasisRequest("DAY"), manual),
                        ExecutionRequestEntity.from(
                                "AUTO-ttl-WATCH_LONG", mphasisRequest("TTL"), ttl),
                        ExecutionRequestEntity.from(
                                "AUTO-recent-WATCH_LONG", mphasisRequest("DAY"), recentlyCancelled),
                        ExecutionRequestEntity.from(
                                "AUTO-young-WATCH_LONG", mphasisRequest("DAY"), young),
                        ExecutionRequestEntity.from(
                                "AUTO-pending-WATCH_LONG", mphasisRequest("DAY"), cancelPending));
        when(marketSessions.isOpen(any())).thenReturn(true);
        when(requests.findByStatusIn(any())).thenReturn(entries);
        entries.forEach(
                entry ->
                        when(requests.findByOrderId(entry.orderId()))
                                .thenReturn(Optional.of(entry)));
        when(kite.orderBookSnapshot())
                .thenReturn(
                        new KiteOrderExecutionProvider.OrderBookSnapshot(
                                Map.of(
                                        "manual",
                                        manual,
                                        "ttl",
                                        ttl,
                                        "recent",
                                        recentlyCancelled,
                                        "young",
                                        young,
                                        "pending",
                                        cancelPending),
                                Map.of()));
        when(audit.hasRecentEvent(
                        eq("AUTOMATED_ENTRY_EXPIRY_CANCEL_REQUEST"),
                        eq("BROKER_ORDER"),
                        eq("recent"),
                        any()))
                .thenReturn(true);

        service().reconcileTrackedOrders();

        verify(kite, never()).cancel(anyString());
    }

    private BrokerOrderRequest mphasisRequest(String validity) {
        return new BrokerOrderRequest(
                "MPHASIS",
                OrderSide.BUY,
                3,
                "LIMIT",
                new BigDecimal("2505.20"),
                null,
                "MIS",
                "NSE",
                validity,
                new BigDecimal("2497"),
                "TTL".equals(validity) ? 2 : null);
    }

    private BrokerOrderResponse mphasisOrder(
            String id, BrokerOrderStatus status, long filled, OffsetDateTime at) {
        return new BrokerOrderResponse(
                id,
                "MPHASIS",
                OrderSide.BUY,
                3,
                filled,
                filled > 0 ? new BigDecimal("2505.20") : null,
                status,
                "",
                at);
    }

    private KiteOrderExecutionProvider.OrderBookSnapshot snapshot(BrokerOrderResponse order) {
        return new KiteOrderExecutionProvider.OrderBookSnapshot(
                Map.of(order.orderId(), order), Map.of());
    }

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

        when(kite.orderBookSnapshot())
                .thenReturn(new KiteOrderExecutionProvider.OrderBookSnapshot(Map.of(), Map.of()));
        BrokerOrderExecutionService service = service();
        assertFalse(service.advanceSessionSquareOff());
        assertFalse(service.advanceSessionSquareOff());

        var sent = ArgumentCaptor.forClass(BrokerOrderRequest.class);
        verify(kite).place(sent.capture(), anyString());
        assertEquals("MARKET", sent.getValue().orderType());
        assertEquals(OrderSide.BUY, sent.getValue().side());
        assertEquals(6, sent.getValue().quantity());
    }

    @Test
    void repeatedExitsForOneSymbolStopBeforeReachingKite() {
        when(requests.countBySymbolAndProtectiveTrueAndCreatedAtGreaterThanEqual(
                        eq("AXISBANK"), any()))
                .thenReturn(8L);
        when(kite.positions())
                .thenReturn(
                        List.of(
                                new BrokerPosition("AXISBANK", "NSE", "MIS", 175, null),
                                new BrokerPosition("SBIN", "NSE", "MIS", 1, null)));
        when(kite.orderBookSnapshot())
                .thenReturn(new KiteOrderExecutionProvider.OrderBookSnapshot(Map.of(), Map.of()));
        when(kite.place(any(BrokerOrderRequest.class), anyString()))
                .thenThrow(new IllegalStateException("timeout"));
        var service = service();
        var target =
                new BrokerOrderRequest(
                        "AXISBANK", OrderSide.BUY, 1, "LIMIT", BigDecimal.valueOf(1385), null,
                        "MIS", "NSE", "DAY", null);

        assertThrows(
                IllegalStateException.class,
                () -> service.placeTarget("TARGET-ENTRY", target, "ENTRY"));
        verify(submissions, never()).reserve(any());

        service.advanceSessionSquareOff();
        var sent = ArgumentCaptor.forClass(BrokerOrderRequest.class);
        verify(kite).place(sent.capture(), anyString());
        assertEquals("SBIN", sent.getValue().symbol());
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

    @Test
    void entryCutoffKeepsProtectiveOrdersWorking() {
        var entry = openOrder("entry", OrderSide.BUY, 2);
        var stop = openOrder("stop", OrderSide.SELL, 1);
        var target = openOrder("target", OrderSide.SELL, 1);
        trackSessionOrders(entry, stop, target);

        assertFalse(service().cancelPendingSessionEntries());
        verify(kite).cancel("entry");
        verify(kite, never()).cancel("stop");
        verify(kite, never()).cancel("target");
        verify(kite, never()).positions();
    }

    @Test
    void squareOffWaitsForExitCancellationAndUsesLatestNetQuantity() {
        var stop = openOrder("stop", OrderSide.SELL, 2);
        var target = openOrder("target", OrderSide.SELL, 2);
        trackSessionOrders(null, stop, target);
        var first =
                new KiteOrderExecutionProvider.OrderBookSnapshot(
                        Map.of("stop", stop, "target", target), Map.of());
        var cancelPending =
                new BrokerOrderResponse(
                        "stop",
                        "SBIN",
                        OrderSide.SELL,
                        2,
                        1,
                        null,
                        BrokerOrderStatus.UNKNOWN,
                        "",
                        OffsetDateTime.now());
        var cancelledTarget =
                new BrokerOrderResponse(
                        "target",
                        "SBIN",
                        OrderSide.SELL,
                        2,
                        0,
                        null,
                        BrokerOrderStatus.CANCELLED,
                        "",
                        OffsetDateTime.now());
        var cancelledStop =
                new BrokerOrderResponse(
                        "stop",
                        "SBIN",
                        OrderSide.SELL,
                        2,
                        1,
                        null,
                        BrokerOrderStatus.CANCELLED,
                        "",
                        OffsetDateTime.now());
        var second =
                new KiteOrderExecutionProvider.OrderBookSnapshot(
                        Map.of("stop", cancelPending, "target", cancelledTarget), Map.of());
        var third =
                new KiteOrderExecutionProvider.OrderBookSnapshot(
                        Map.of("stop", cancelledStop, "target", cancelledTarget), Map.of());
        when(kite.orderBookSnapshot()).thenReturn(first, second, third);
        when(kite.positions())
                .thenReturn(
                        List.of(new BrokerPosition("SBIN", "NSE", "MIS", 2, null)),
                        List.of(new BrokerPosition("SBIN", "NSE", "MIS", 1, null)),
                        List.of(new BrokerPosition("SBIN", "NSE", "MIS", 1, null)));
        when(kite.place(any(BrokerOrderRequest.class), anyString()))
                .thenThrow(new IllegalStateException("response lost"));

        var service = service();
        assertFalse(service.advanceSessionSquareOff());
        assertFalse(service.advanceSessionSquareOff());
        verify(kite).cancel("stop");
        verify(kite).cancel("target");
        verify(kite, never()).place(any(BrokerOrderRequest.class), anyString());

        assertFalse(service.advanceSessionSquareOff());
        var order = ArgumentCaptor.forClass(BrokerOrderRequest.class);
        verify(kite).place(order.capture(), anyString());
        assertEquals(1, order.getValue().quantity());
        assertEquals(OrderSide.SELL, order.getValue().side());
    }

    private BrokerOrderResponse openOrder(String id, OrderSide side, long quantity) {
        return new BrokerOrderResponse(
                id,
                "SBIN",
                side,
                quantity,
                0,
                null,
                BrokerOrderStatus.OPEN,
                "",
                OffsetDateTime.now());
    }

    private void trackSessionOrders(
            BrokerOrderResponse entry, BrokerOrderResponse stop, BrokerOrderResponse target) {
        var exit =
                new BrokerOrderRequest(
                        "SBIN",
                        OrderSide.SELL,
                        1,
                        "LIMIT",
                        BigDecimal.valueOf(1000),
                        null,
                        "MIS",
                        "NSE",
                        "DAY",
                        null);
        var orders = new HashMap<String, BrokerOrderResponse>();
        orders.put("stop", stop);
        orders.put("target", target);
        when(requests.findByOrderId("stop"))
                .thenReturn(
                        Optional.of(
                                ExecutionRequestEntity.fromProtective(
                                        "stop-key", exit, stop, "entry")));
        when(requests.findByOrderId("target"))
                .thenReturn(
                        Optional.of(
                                ExecutionRequestEntity.fromTarget(
                                        "target-key", exit, target, "entry")));
        if (entry != null) {
            orders.put("entry", entry);
            var buy =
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
                            null);
            when(requests.findByOrderId("entry"))
                    .thenReturn(Optional.of(ExecutionRequestEntity.from("entry-key", buy, entry)));
        }
        when(kite.orderBookSnapshot())
                .thenReturn(new KiteOrderExecutionProvider.OrderBookSnapshot(orders, Map.of()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void importsExitFillAndCleansUpTheWorkingStop(boolean scheduledSquareOff) {
        var now = OffsetDateTime.now();
        var entryRequest =
                new BrokerOrderRequest(
                        "SBIN",
                        OrderSide.BUY,
                        1,
                        "LIMIT",
                        BigDecimal.valueOf(1000),
                        null,
                        "MIS",
                        "NSE",
                        "DAY",
                        BigDecimal.valueOf(990));
        var entryResponse =
                new BrokerOrderResponse(
                        "entry",
                        "SBIN",
                        OrderSide.BUY,
                        1,
                        1,
                        BigDecimal.valueOf(1000),
                        BrokerOrderStatus.COMPLETE,
                        "",
                        now);
        var exitResponse =
                new BrokerOrderResponse(
                        "exit",
                        "SBIN",
                        OrderSide.SELL,
                        1,
                        1,
                        BigDecimal.valueOf(1004),
                        BrokerOrderStatus.COMPLETE,
                        "",
                        now);
        var entry = ExecutionRequestEntity.from("entry-key", entryRequest, entryResponse);
        var stop = openOrder("stop", OrderSide.SELL, 1);
        trackSessionOrders(null, stop, openOrder("target", OrderSide.SELL, 1));
        when(requests.findByParentOrderIdAndExitRole("entry", "TARGET"))
                .thenReturn(Optional.empty());

        when(requests.findByParentOrderIdAndExitRole("entry", "STOP"))
                .thenAnswer(invocation -> requests.findByOrderId("stop"));
        when(requests.findByProtectiveFalseAndStatusIn(any())).thenReturn(List.of(entry));
        when(requests.findByOrderId("entry")).thenReturn(Optional.of(entry));
        if (scheduledSquareOff) {
            var request =
                    new BrokerOrderRequest(
                            "SBIN",
                            OrderSide.SELL,
                            1,
                            "MARKET",
                            null,
                            null,
                            "MIS",
                            "NSE",
                            "DAY",
                            null);
            when(requests.findByOrderId("exit"))
                    .thenReturn(
                            Optional.of(
                                    ExecutionRequestEntity.fromSquareOff(
                                            "square-off-key", request, exitResponse)));
        }
        when(kite.orderBookSnapshot())
                .thenReturn(
                        new KiteOrderExecutionProvider.OrderBookSnapshot(
                                Map.of("entry", entryResponse, "exit", exitResponse, "stop", stop),
                                Map.of()));
        when(kite.sessionTrades())
                .thenReturn(
                        List.of(
                                new KiteOrderExecutionProvider.SessionTrade(
                                        "NSE",
                                        "MIS",
                                        new BrokerTrade(
                                                "1",
                                                "entry",
                                                "SBIN",
                                                OrderSide.BUY,
                                                1,
                                                BigDecimal.valueOf(1000),
                                                now.minusMinutes(1))),
                                new KiteOrderExecutionProvider.SessionTrade(
                                        "NSE",
                                        "MIS",
                                        new BrokerTrade(
                                                "2",
                                                "exit",
                                                "SBIN",
                                                OrderSide.SELL,
                                                1,
                                                BigDecimal.valueOf(1004),
                                                now))));
        when(kite.positions()).thenReturn(List.of());

        service().reconcileTrackedOrders();

        assertEquals(1, entry.exitFilledQuantity());
        assertEquals(0, BigDecimal.valueOf(4).compareTo(entry.realisedPnl()));
        assertEquals(
                scheduledSquareOff ? "SQUARE_OFF_FILLS" : "EXTERNAL_EXIT_FILLS", entry.pnlSource());
        verify(kite).cancel("stop");
        verify(kite, never()).place(any(BrokerOrderRequest.class), anyString());
    }

    @Test
    void clearsPastProtectionIncidentWhenKiteConfirmsNoRemainingExposureForTheSymbol() {
        var entry = protectionIncident(2);
        var other = openOrder("external", OrderSide.SELL, 1);
        when(kite.orderBookSnapshot())
                .thenReturn(
                        new KiteOrderExecutionProvider.OrderBookSnapshot(
                                Map.of(other.orderId(), other), Map.of()));
        when(kite.positions())
                .thenReturn(List.of(new BrokerPosition("SBIN", "NSE", "MIS", 1, null)));
        when(kite.holdingSymbols()).thenReturn(Set.of("INFY"));
        var service = service();

        service.reconcileTrackedOrders();
        service.reconcileTrackedOrders();

        assertFalse(entry.hasProtectionIncident());
        assertEquals(0, entry.exitFilledQuantity());
        assertNull(entry.realisedPnl());
        verify(kite).positions();
        verify(kite).holdingSymbols();
        verify(audit)
                .record(
                        eq("EXIT_PROTECTION_RESOLVED"),
                        eq("BROKER_ORDER"),
                        eq(entry.orderId()),
                        contains("prior-session"));
        verify(kite, never()).place(any(BrokerOrderRequest.class), anyString());
        verify(kite, never()).cancel(anyString());
    }

    @Test
    void keepsIncidentWhenThereIsAWorkingKiteOrderForThatSymbol() {
        var entry = protectionIncident(2);
        var working =
                new BrokerOrderResponse(
                        "external",
                        "KOTAKBANK",
                        OrderSide.SELL,
                        1,
                        0,
                        null,
                        BrokerOrderStatus.OPEN,
                        "",
                        OffsetDateTime.now());
        when(kite.orderBookSnapshot())
                .thenReturn(
                        new KiteOrderExecutionProvider.OrderBookSnapshot(
                                Map.of(working.orderId(), working), Map.of()));

        service().reconcileTrackedOrders();

        assertTrue(entry.hasProtectionIncident());
        verify(kite, never()).positions();
    }

    @Test
    void keepsIncidentWhenThereIsAnUnconfirmedLocalSubmission() {
        var entry = protectionIncident(2);
        var unresolved =
                ExecutionRequestEntity.fromProtective(
                        "unresolved-stop",
                        protectionRequest(),
                        new BrokerOrderResponse(
                                null,
                                entry.symbol(),
                                OrderSide.SELL,
                                1,
                                0,
                                null,
                                BrokerOrderStatus.UNKNOWN,
                                "",
                                entry.createdAt()),
                        entry.orderId());
        when(requests.findByStatusIn(any())).thenReturn(List.of(unresolved));

        service().reconcileTrackedOrders();

        assertTrue(entry.hasProtectionIncident());
        verify(kite, never()).positions();
    }

    @Test
    void keepsIncidentWhenKiteShowsAnOpenPosition() {
        var entry = protectionIncident(2);
        when(kite.positions())
                .thenReturn(List.of(new BrokerPosition(entry.symbol(), "NSE", "MIS", -1, null)));

        service().reconcileTrackedOrders();

        assertTrue(entry.hasProtectionIncident());
        verify(kite, never()).holdingSymbols();
    }

    @Test
    void keepsIncidentWhenTheUnconfirmedExitMayHaveBecomeADeliveryHolding() {
        var entry = protectionIncident(2);
        when(kite.holdingSymbols()).thenReturn(Set.of(entry.symbol()));

        service().reconcileTrackedOrders();

        assertTrue(entry.hasProtectionIncident());
        verify(requests, never()).save(entry);
    }

    @Test
    void keepsIncidentWhenKiteExposureReadFailsAndRetriesOnTheNextPoll() {
        var entry = protectionIncident(2);
        when(kite.holdingSymbols())
                .thenThrow(new IllegalStateException("Kite portfolio is unavailable"))
                .thenReturn(Set.of());
        var service = service();

        service.reconcileTrackedOrders();
        assertTrue(entry.hasProtectionIncident());
        service.reconcileTrackedOrders();
        assertFalse(entry.hasProtectionIncident());
    }

    @Test
    void missingSameDayEntryDoesNotQualifyForPastSessionRecovery() {
        var entry = protectionIncident(0);

        service().reconcileTrackedOrders();

        assertTrue(entry.hasProtectionIncident());
        verify(kite, never()).positions();
    }

    private ExecutionRequestEntity protectionIncident(int daysOld) {
        var request = protectionRequest();
        var created = OffsetDateTime.now(ZoneOffset.ofHoursMinutes(5, 30)).minusDays(daysOld);
        var entry =
                ExecutionRequestEntity.from(
                        "kotak-entry",
                        request,
                        new BrokerOrderResponse(
                                "kotak-entry",
                                request.symbol(),
                                request.side(),
                                1,
                                1,
                                BigDecimal.valueOf(400),
                                BrokerOrderStatus.COMPLETE,
                                "",
                                created));
        entry.updateProtectionIncident(
                "Protective exit was rejected before the position could be verified");
        when(requests.findByProtectiveFalseAndStatusIn(any())).thenReturn(List.of(entry));
        when(requests.findByOrderId(entry.orderId())).thenReturn(Optional.of(entry));
        when(kite.orderBookSnapshot())
                .thenReturn(new KiteOrderExecutionProvider.OrderBookSnapshot(Map.of(), Map.of()));
        return entry;
    }

    private BrokerOrderRequest protectionRequest() {
        return new BrokerOrderRequest(
                "KOTAKBANK",
                OrderSide.BUY,
                1,
                "LIMIT",
                BigDecimal.valueOf(400),
                null,
                "MIS",
                "NSE",
                "DAY",
                BigDecimal.valueOf(398));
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
                transactionManager(),
                marketSessions);
    }
}
