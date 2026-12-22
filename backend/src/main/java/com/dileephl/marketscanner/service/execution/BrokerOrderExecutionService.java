package com.dileephl.marketscanner.service.execution;

import com.dileephl.marketscanner.config.AutomatedExecutionProperties;
import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.config.LiveExecutionProperties;
import com.dileephl.marketscanner.dto.BrokerDayPosition;
import com.dileephl.marketscanner.dto.BrokerOrderRequest;
import com.dileephl.marketscanner.dto.BrokerOrderResponse;
import com.dileephl.marketscanner.dto.BrokerPosition;
import com.dileephl.marketscanner.dto.BrokerTrade;
import com.dileephl.marketscanner.dto.ExecutionOrderEventView;
import com.dileephl.marketscanner.dto.ExecutionOrderHistoryPage;
import com.dileephl.marketscanner.dto.ExecutionOrderView;
import com.dileephl.marketscanner.dto.OrderPreview;
import com.dileephl.marketscanner.dto.PagedResponse;
import com.dileephl.marketscanner.entity.ExecutionOrderEventEntity;
import com.dileephl.marketscanner.entity.ExecutionRequestEntity;
import com.dileephl.marketscanner.entity.ExecutionTradeEntity;
import com.dileephl.marketscanner.integration.zerodha.KiteOrderExecutionProvider;
import com.dileephl.marketscanner.integration.zerodha.KiteOrderExecutionProvider.PlacementRejectedException;
import com.dileephl.marketscanner.model.BrokerOrderStatus;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.model.TradingMode;
import com.dileephl.marketscanner.repository.ExecutionOrderEventRepository;
import com.dileephl.marketscanner.repository.ExecutionRequestRepository;
import com.dileephl.marketscanner.repository.ExecutionTradeRepository;
import com.dileephl.marketscanner.repository.MarketInstrumentRepository;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.TradingProfileService;
import com.dileephl.marketscanner.service.audit.AuditTrailService;
import com.dileephl.marketscanner.util.ExecutionPnlCalculator;
import com.dileephl.marketscanner.util.SessionExitMatcher;
import com.dileephl.marketscanner.util.TradingHistoryWindow;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Handles broker order admission, lifecycle and exit protection. */
@Service
public class BrokerOrderExecutionService {

    private static final Logger LOG = LoggerFactory.getLogger(BrokerOrderExecutionService.class);
    private static final String UNKNOWN = BrokerOrderStatus.UNKNOWN.name();
    private static final List<String> UNRESOLVED =
            List.of("PENDING", "OPEN", "PARTIALLY_FILLED", UNKNOWN);
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final String ENTRY_EXPIRY_CANCEL_REQUEST =
            "AUTOMATED_ENTRY_EXPIRY_CANCEL_REQUEST";
    private static final Duration ENTRY_CANCEL_RETRY_DELAY = Duration.ofSeconds(30);
    private static final int MAX_RECENT_EXITS_PER_SYMBOL = 8;
    private static final Duration EXIT_LIMIT_WINDOW = Duration.ofMinutes(10);

    private final BrokerSubmissionStore submissions;
    private final TransactionTemplate reconciliationTransaction;
    private final TradingProfileService profiles;
    private final ExecutionPreviewService previews;
    private final KiteOrderExecutionProvider provider;
    private final SafetyService safety;
    private final ExecutionRequestRepository requests;
    private final ExecutionOrderEventRepository events;
    private final AuditTrailService audit;
    private final LiveOrderRiskService liveRisk;
    private final KiteConnectProperties kiteProperties;
    private final LiveExecutionProperties liveExecutionProperties;
    private final AutomatedExecutionProperties automationProperties;
    private final MarketInstrumentRepository instruments;
    private final ExecutionTradeRepository trades;
    private final MarketSessionService marketSessions;

    public BrokerOrderExecutionService(
            TradingProfileService profiles,
            ExecutionPreviewService previews,
            KiteOrderExecutionProvider provider,
            SafetyService safety,
            ExecutionRequestRepository requests,
            ExecutionOrderEventRepository events,
            AuditTrailService audit,
            LiveOrderRiskService liveRisk,
            KiteConnectProperties kiteProperties,
            LiveExecutionProperties liveExecutionProperties,
            AutomatedExecutionProperties automationProperties,
            MarketInstrumentRepository instruments,
            ExecutionTradeRepository trades,
            BrokerSubmissionStore submissions,
            PlatformTransactionManager transactionManager,
            MarketSessionService marketSessions) {
        this.marketSessions = marketSessions;
        reconciliationTransaction = new TransactionTemplate(transactionManager);
        reconciliationTransaction.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.submissions = submissions;
        this.profiles = profiles;
        this.previews = previews;
        this.provider = provider;
        this.safety = safety;
        this.requests = requests;
        this.events = events;
        this.audit = audit;
        this.liveRisk = liveRisk;
        this.kiteProperties = kiteProperties;
        this.liveExecutionProperties = liveExecutionProperties;
        this.automationProperties = automationProperties;
        this.instruments = instruments;
        this.trades = trades;
    }

    @Transactional
    public synchronized BrokerOrderResponse place(
            String idempotencyKey, BrokerOrderRequest request) {
        if (idempotencyKey == null || idempotencyKey.isBlank())
            throw new IllegalArgumentException("Idempotency-Key header is required");
        requireLive();
        validateRequest(request);
        validateRisk(request);
        String symbol = request.symbol().trim().toUpperCase();
        String key = idempotencyKey.trim();
        return requests.findByIdempotencyKey(key)
                .map(
                        existing -> {
                            if (!existing.matches(request)) {
                                throw new IllegalArgumentException(
                                        "Idempotency-Key was already used for a different order"
                                                + " payload");
                            }
                            audit.record(
                                    "BROKER_ORDER_IDEMPOTENT_REPLAY",
                                    "EXECUTION_REQUEST",
                                    key,
                                    "key=" + key);
                            return existing.response();
                        })
                .orElseGet(
                        () -> {
                            if (requests.existsBySymbolAndStatusIn(symbol, List.of(UNKNOWN))) {
                                throw new IllegalStateException(
                                        "A Kite submission is still unresolved for " + symbol);
                            }
                            if (requests.existsBySymbolAndSideAndStatusIn(
                                    symbol, request.side().name(), List.of("PENDING", "OPEN"))) {
                                throw new IllegalStateException(
                                        "An active broker order already exists for "
                                                + symbol
                                                + " "
                                                + request.side());
                            }
                            LiveOrderRiskService.RiskCheck risk =
                                    liveRisk.verify(
                                            request, OffsetDateTime.now(ZoneId.of("Asia/Kolkata")));
                            if (!risk.allowed())
                                throw new IllegalStateException(
                                        "Live order blocked by safety checks: "
                                                + String.join("; ", risk.reasons()));
                            return submit(
                                    request,
                                    pending -> ExecutionRequestEntity.from(key, request, pending));
                        });
    }

    /** Protects broker-confirmed fills even when new entries are blocked. */
    @Transactional
    synchronized BrokerOrderResponse placeProtective(
            String idempotencyKey, BrokerOrderRequest request, String parentOrderId) {
        requireLiveForProtective();
        if (parentOrderId == null || parentOrderId.isBlank())
            throw new IllegalArgumentException("Parent order id is required");
        validateProtectiveRequest(request);
        String key = idempotencyKey == null ? "" : idempotencyKey.trim();
        if (key.isBlank())
            throw new IllegalArgumentException("Protective idempotency key is required");
        return requests.findByIdempotencyKey(key)
                .map(
                        existing -> {
                            if (!existing.matches(request)) {
                                throw new IllegalArgumentException(
                                        "Protective idempotency key was already used for a"
                                                + " different order payload");
                            }
                            return existing.response();
                        })
                .orElseGet(
                        () -> {
                            return submit(
                                    request,
                                    pending ->
                                            ExecutionRequestEntity.fromProtective(
                                                    key, request, pending, parentOrderId));
                        });
    }

    @Transactional
    synchronized BrokerOrderResponse placeTarget(
            String idempotencyKey, BrokerOrderRequest request, String parentOrderId) {
        requireLiveForProtective();
        if (parentOrderId == null || parentOrderId.isBlank())
            throw new IllegalArgumentException("Parent order id is required");
        validateTargetRequest(request);
        String key = idempotencyKey == null ? "" : idempotencyKey.trim();
        if (key.isBlank()) throw new IllegalArgumentException("Target idempotency key is required");
        return requests.findByIdempotencyKey(key)
                .map(
                        existing -> {
                            if (!existing.matches(request)) {
                                throw new IllegalArgumentException(
                                        "Target idempotency key was already used for a different"
                                                + " order payload");
                            }
                            return existing.response();
                        })
                .orElseGet(
                        () -> {
                            return submit(
                                    request,
                                    pending ->
                                            ExecutionRequestEntity.fromTarget(
                                                    key, request, pending, parentOrderId));
                        });
    }

    private BrokerOrderResponse submit(
            BrokerOrderRequest request,
            Function<BrokerOrderResponse, ExecutionRequestEntity> trackingRow) {
        provider.validatePlacement(request);
        String tag = UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        BrokerOrderResponse pending =
                new BrokerOrderResponse(
                        null,
                        request.symbol().trim().toUpperCase(Locale.ROOT),
                        request.side(),
                        request.quantity(),
                        0,
                        null,
                        BrokerOrderStatus.UNKNOWN,
                        "Kite submission requires confirmation. Tag: " + tag,
                        OffsetDateTime.now());
        ExecutionRequestEntity tracked = trackingRow.apply(pending);
        if (tracked.protective() && exitLimitReached(pending.symbol())) {
            throw new IllegalStateException(
                    "Too many recent exit orders for "
                            + pending.symbol()
                            + ". Verify its orders and net position in Kite.");
        }
        tracked.assignBrokerTag(tag);
        submissions.reserve(tracked);

        BrokerOrderResponse response;
        try {
            response = provider.place(request, tag);
        } catch (PlacementRejectedException error) {
            BrokerOrderResponse rejected =
                    new BrokerOrderResponse(
                            null,
                            pending.symbol(),
                            pending.side(),
                            pending.quantity(),
                            0,
                            null,
                            BrokerOrderStatus.REJECTED,
                            error.getMessage(),
                            OffsetDateTime.now());
            submissions.confirm(tag, rejected);
            audit.record(
                    "BROKER_ORDER_SUBMISSION_REJECTED",
                    "EXECUTION_REQUEST",
                    tag,
                    error.getMessage());
            return rejected;
        } catch (RuntimeException error) {
            LOG.error(
                    "Kite submission unresolved for {} (tag {}). Verify the order in Kite.",
                    pending.symbol(),
                    tag,
                    error);
            audit.record(
                    "BROKER_ORDER_SUBMISSION_UNKNOWN", "EXECUTION_REQUEST", tag, pending.message());
            return pending;
        }
        BrokerOrderResponse confirmed = submissions.confirm(tag, response);
        String eventType =
                switch (tracked.exitRole()) {
                    case "STOP" -> "PROTECTIVE_ORDER_SUBMITTED";
                    case "TARGET" -> "TARGET_ORDER_SUBMITTED";
                    case "SQUARE_OFF" -> "BROKER_SQUARE_OFF_SUBMITTED";
                    default -> "BROKER_ORDER_SUBMITTED";
                };
        audit.record(
                eventType,
                "BROKER_ORDER",
                confirmed.orderId(),
                "symbol=" + confirmed.symbol() + ", quantity=" + confirmed.quantity());
        return confirmed;
    }

    /** Stops a repeating exit from building a new position. */
    private boolean exitLimitReached(String symbol) {
        return requests.countBySymbolAndProtectiveTrueAndCreatedAtGreaterThanEqual(
                        symbol, OffsetDateTime.now().minus(EXIT_LIMIT_WINDOW))
                >= MAX_RECENT_EXITS_PER_SYMBOL;
    }

    private void recoverSubmissions(
            List<ExecutionRequestEntity> pending, Map<String, List<BrokerOrderResponse>> matches) {
        for (ExecutionRequestEntity request : pending) {
            String tag = request.brokerTag();
            List<BrokerOrderResponse> orders = matches.getOrDefault(tag, List.of());
            if (orders.size() > 1) {
                LOG.error(
                        "Multiple Kite orders match tag {} for {}. Manual reconciliation required.",
                        tag,
                        request.symbol());
                continue;
            }
            if (orders.isEmpty()) {
                reportOverdue(Set.of(tag));
                continue;
            }
            BrokerOrderResponse order = orders.getFirst();
            if (!request.symbol().equalsIgnoreCase(order.symbol())
                    || !request.side().equals(order.side().name())
                    || request.quantity() != order.quantity()) {
                LOG.error(
                        "Kite order {} does not match submission tag {}. Manual reconciliation"
                                + " required.",
                        order.orderId(),
                        tag);
                continue;
            }
            submissions.confirm(tag, order);
            audit.record(
                    "BROKER_ORDER_SUBMISSION_RECOVERED",
                    "BROKER_ORDER",
                    order.orderId(),
                    "tag=" + tag);
        }
    }

    private void reportOverdue(Set<String> tags) {
        for (String tag : tags) {
            if (submissions.reportOverdue(tag)) {
                LOG.error(
                        "Kite submission {} remains unresolved. Verify orders and the net position"
                                + " in Kite.",
                        tag);
            }
        }
    }

    @Transactional
    synchronized BrokerOrderResponse modifyProtective(String orderId, BrokerOrderRequest request) {
        requireLiveForProtective();
        ExecutionRequestEntity tracked = requireTracked(orderId);
        if (!tracked.protective())
            throw new IllegalArgumentException(
                    "Only a protective order can be modified by this path");
        validateProtectiveRequest(request);
        return persist(provider.modify(orderId, request), "PROTECTIVE_ORDER_MODIFIED");
    }

    @Transactional
    synchronized BrokerOrderResponse modifyTarget(String orderId, BrokerOrderRequest request) {
        requireLiveForProtective();
        ExecutionRequestEntity tracked = requireTracked(orderId);
        if (!"TARGET".equals(tracked.exitRole()))
            throw new IllegalArgumentException("Only a target order can be modified by this path");
        validateTargetRequest(request);
        return persist(provider.modify(orderId, request), "TARGET_ORDER_MODIFIED");
    }

    public List<BrokerPosition> currentPositions() {
        requireLiveForProtective();
        return provider.positions();
    }

    @Transactional
    public BrokerOrderResponse status(String orderId) {
        requireLive();
        requireTracked(orderId);
        return persist(provider.status(orderId), "BROKER_ORDER_STATUS_RECONCILED");
    }

    @Transactional
    public BrokerOrderResponse cancel(String orderId) {
        requireLive();
        requireTracked(orderId);
        return cancelTrackedOrder(orderId, "User requested cancellation");
    }

    private BrokerOrderResponse cancelTrackedOrder(String orderId, String reason) {
        audit.record("ORDER_CANCEL_INTENT", "BROKER_ORDER", orderId, reason);
        return persist(provider.cancel(orderId), "BROKER_ORDER_CANCEL_REQUESTED");
    }

    @Transactional
    public BrokerOrderResponse modify(String orderId, BrokerOrderRequest request) {
        requireLive();
        requireTracked(orderId);
        validateRequest(request);
        validateRisk(request);
        return persist(provider.modify(orderId, request), "BROKER_ORDER_MODIFY_REQUESTED");
    }

    @Transactional
    public List<BrokerOrderResponse> cancelOpenOrders() {
        if (profiles.current().mode() != TradingMode.LIVE) {
            throw new IllegalStateException(
                    "Open-order cancellation requires explicit LIVE trading mode");
        }
        requireLive();
        return provider.cancelOpenOrders().stream()
                .map(response -> persist(response, "BROKER_ORDER_CANCEL_REQUESTED"))
                .toList();
    }

    @Transactional
    public List<BrokerOrderResponse> cancelTrackedOpenOrders() {
        requireLive();
        List<BrokerOrderResponse> responses = new ArrayList<>();
        for (ExecutionRequestEntity request :
                requests.findByStatusIn(List.of("PENDING", "OPEN", "PARTIALLY_FILLED"))) {
            responses.add(
                    cancelTrackedOrder(request.orderId(), "User requested bulk cancellation"));
        }
        return List.copyOf(responses);
    }

    /** Emergency path: cancellation remains allowed after the kill switch is enabled. */
    @Transactional
    public List<BrokerOrderResponse> cancelTrackedOpenOrdersForSafety() {
        if (profiles.current().mode() != TradingMode.LIVE) return List.of();
        List<BrokerOrderResponse> responses = new ArrayList<>();
        for (ExecutionRequestEntity request :
                requests.findByStatusIn(List.of("PENDING", "OPEN", "PARTIALLY_FILLED"))) {
            try {
                responses.add(
                        persist(
                                provider.cancel(request.orderId()),
                                "BROKER_ORDER_EMERGENCY_CANCEL_REQUESTED"));
            } catch (RuntimeException error) {
                audit.record(
                        "BROKER_ORDER_EMERGENCY_CANCEL_FAILED",
                        "BROKER_ORDER",
                        request.orderId(),
                        error.getMessage());
            }
        }
        return List.copyOf(responses);
    }

    public synchronized boolean cancelPendingSessionEntries() {
        requireLiveForProtective();
        var snapshot = provider.orderBookSnapshot();
        var working = workingSessionOrders(snapshot);
        boolean pendingEntries = requestSessionCancellations(working, false, List.of());
        return !pendingEntries
                && unverifiedSessionOrders(snapshot).stream()
                        .noneMatch(order -> !order.protective());
    }

    public synchronized boolean advanceSessionSquareOff() {
        requireLiveForProtective();
        var snapshot = provider.orderBookSnapshot();
        var working = workingSessionOrders(snapshot);
        if (working.stream()
                .anyMatch(
                        item ->
                                item.response().symbol() == null
                                        || item.response().symbol().isBlank())) {
            throw new IllegalStateException(
                    "A working Kite order has no symbol; square-off is deferred");
        }
        List<ExecutionRequestEntity> unresolved = unverifiedSessionOrders(snapshot);
        boolean pendingCancels = requestSessionCancellations(working, true, unresolved);
        Set<String> blockedSymbols =
                working.stream()
                        .map(item -> item.response().symbol())
                        .filter(Objects::nonNull)
                        .map(symbol -> symbol.toUpperCase(Locale.ROOT))
                        .collect(Collectors.toSet());
        unresolved.forEach(order -> blockedSymbols.add(order.symbol().toUpperCase(Locale.ROOT)));

        // Use fresh net quantities after reading the order book. A cancellation
        // requested in this pass still blocks that symbol until Kite confirms it.
        List<BrokerPosition> positions =
                provider.positions().stream()
                        .filter(BrokerPosition::open)
                        .filter(position -> "MIS".equalsIgnoreCase(position.product()))
                        .toList();
        submitSessionSquareOffs(positions, blockedSymbols);
        return positions.isEmpty()
                && !pendingCancels
                && unresolved.isEmpty()
                && working.stream().noneMatch(item -> "SQUARE_OFF".equals(item.role()));
    }

    private List<WorkingSessionOrder> workingSessionOrders(
            KiteOrderExecutionProvider.OrderBookSnapshot snapshot) {
        return snapshot.orders().values().stream()
                .filter(this::workingOrder)
                .map(
                        order ->
                                new WorkingSessionOrder(
                                        order,
                                        requests.findByOrderId(order.orderId())
                                                .filter(
                                                        tracked ->
                                                                tracked.product() == null
                                                                        || "MIS"
                                                                                .equalsIgnoreCase(
                                                                                        tracked
                                                                                                .product()))
                                                .map(ExecutionRequestEntity::exitRole)
                                                .orElse("EXTERNAL")))
                .toList();
    }

    private boolean workingOrder(BrokerOrderResponse order) {
        return order.status() != BrokerOrderStatus.COMPLETE
                && order.status() != BrokerOrderStatus.CANCELLED
                && order.status() != BrokerOrderStatus.REJECTED;
    }

    private List<ExecutionRequestEntity> unverifiedSessionOrders(
            KiteOrderExecutionProvider.OrderBookSnapshot snapshot) {
        OffsetDateTime start =
                LocalDate.now(ZoneId.of("Asia/Kolkata"))
                        .atStartOfDay(ZoneId.of("Asia/Kolkata"))
                        .toOffsetDateTime();
        return requests
                .findByStatusIn(List.of("PENDING", "OPEN", "PARTIALLY_FILLED", UNKNOWN))
                .stream()
                .filter(order -> !order.createdAt().isBefore(start))
                .filter(order -> order.product() == null || "MIS".equalsIgnoreCase(order.product()))
                .filter(
                        order ->
                                order.orderId() == null
                                        || !snapshot.orders().containsKey(order.orderId()))
                .toList();
    }

    private boolean requestSessionCancellations(
            List<WorkingSessionOrder> working,
            boolean includeExits,
            List<ExecutionRequestEntity> unresolved) {
        Set<String> entryBlockedSymbols =
                working.stream()
                        .filter(
                                item ->
                                        !"STOP".equals(item.role())
                                                && !"TARGET".equals(item.role()))
                        .map(item -> item.response().symbol())
                        .collect(Collectors.toSet());
        if (includeExits) {
            unresolved.stream()
                    .map(ExecutionRequestEntity::symbol)
                    .forEach(entryBlockedSymbols::add);
        }
        boolean foundWorkingOrder = false;
        for (WorkingSessionOrder item : working) {
            boolean entry = "ENTRY".equals(item.role());
            boolean exit = "STOP".equals(item.role()) || "TARGET".equals(item.role());
            if (!entry && !(includeExits && exit)) continue;
            foundWorkingOrder = true;

            BrokerOrderResponse order = item.response();
            if (order.status() == BrokerOrderStatus.UNKNOWN
                    || (exit && entryBlockedSymbols.contains(order.symbol()))) continue;
            try {
                audit.record(
                        "ORDER_CANCEL_INTENT",
                        "BROKER_ORDER",
                        order.orderId(),
                        entry
                                ? "Scheduled entry cutoff"
                                : "Preparing confirmed session square-off");
                // Kite acknowledges the request before the exchange confirms cancellation.
                // The normal reconciler records the final state from the broker order book.
                provider.cancel(order.orderId());
            } catch (RuntimeException error) {
                audit.record(
                        "SESSION_ORDER_CANCEL_FAILED",
                        "BROKER_ORDER",
                        order.orderId(),
                        error.getMessage());
            }
        }
        return foundWorkingOrder;
    }

    private record WorkingSessionOrder(BrokerOrderResponse response, String role) {}

    public synchronized List<BrokerOrderResponse> reconcileTrackedOrders() {
        requireLiveForProtective();
        List<ExecutionRequestEntity> pending = submissions.pending();
        List<ExecutionRequestEntity> candidates = reconciliationCandidates();
        if (pending.isEmpty() && candidates.isEmpty()) return List.of();

        KiteOrderExecutionProvider.OrderBookSnapshot snapshot;
        try {
            snapshot = provider.orderBookSnapshot();
        } catch (RuntimeException error) {
            reportOverdue(
                    pending.stream()
                            .map(ExecutionRequestEntity::brokerTag)
                            .collect(Collectors.toSet()));
            throw error;
        }
        if (!pending.isEmpty()) {
            recoverSubmissions(pending, snapshot.byTag());
            candidates = reconciliationCandidates();
        }

        Map<String, BrokerOrderResponse> observed = new LinkedHashMap<>();
        for (ExecutionRequestEntity candidate : candidates) {
            String orderId = candidate.orderId();
            try {
                BrokerOrderResponse response = snapshot.orders().get(orderId);
                if (response == null) continue;
                BrokerOrderResponse previous = candidate.response();
                if (previous.status() != response.status()
                        || previous.quantity() != response.quantity()
                        || previous.filledQuantity() != response.filledQuantity()
                        || !sameAmount(previous.averagePrice(), response.averagePrice())
                        || !Objects.equals(
                                previous.message(),
                                response.message() == null ? "" : response.message())) {
                    reconciliationTransaction.executeWithoutResult(
                            transaction -> persist(response, "BROKER_ORDER_STATUS_POLLED"));
                }
                observed.put(orderId, response);
            } catch (RuntimeException error) {
                LOG.warn("Unable to reconcile Kite status for order {}", orderId, error);
            }
        }
        try {
            reconcileSessionExits(candidates, snapshot, observed);
        } catch (RuntimeException error) {
            LOG.warn("Unable to reconcile Kite session exit fills", error);
        }
        for (ExecutionRequestEntity candidate : candidates) {
            if (!observed.containsKey(candidate.orderId())) continue;
            try {
                reconciliationTransaction.executeWithoutResult(
                        transaction -> {
                            ExecutionRequestEntity tracked = requireTracked(candidate.orderId());
                            if (!tracked.protective() && tracked.hasProtectionIncident()) {
                                refreshProtectionIncident(tracked);
                            }
                            if (tracked.protective()) {
                                String parentId = tracked.parentOrderId();
                                if (parentId == null || observed.containsKey(parentId)) return;
                                var parent = requests.findByOrderId(parentId).orElse(null);
                                if (!cancelExitsForClosedEntry(parent)) {
                                    reconcileExitPair(parentId);
                                    reconcileOutcome(parentId);
                                }
                            } else {
                                if (cancelExitsForClosedEntry(tracked)) return;
                                if (marketSessions.isSquareOffDue(OffsetDateTime.now())) {
                                    reconcileExitPair(tracked.orderId());
                                } else {
                                    ensureExitOrders(tracked, observed.get(tracked.orderId()));
                                }
                                reconcileOutcome(tracked.orderId());
                            }
                        });
            } catch (RuntimeException error) {
                LOG.warn(
                        "Unable to reconcile exit lifecycle for order {}",
                        candidate.orderId(),
                        error);
            }
        }
        expireDayEntries(candidates, observed);
        try {
            recoverPriorSessionProtection(candidates, snapshot);
        } catch (RuntimeException error) {
            LOG.warn("Unable to verify prior-session exit protection with Kite", error);
        }
        return List.copyOf(observed.values());
    }

    private void expireDayEntries(
            List<ExecutionRequestEntity> candidates, Map<String, BrokerOrderResponse> observed) {
        OffsetDateTime now = OffsetDateTime.now(INDIA);
        if (!marketSessions.isOpen(now) || marketSessions.isCancelPendingDue(now)) return;
        OffsetDateTime expiry = now.minus(AutomatedExecutionProperties.ENTRY_LIFETIME);
        OffsetDateTime retryCutoff = now.minus(ENTRY_CANCEL_RETRY_DELAY);

        for (ExecutionRequestEntity entry : candidates) {
            if (!entry.automatedEntry()
                    || !"DAY".equalsIgnoreCase(entry.validity())
                    || entry.createdAt().isAfter(expiry)) continue;
            BrokerOrderResponse order = observed.get(entry.orderId());
            if (order == null
                    || (order.status() != BrokerOrderStatus.OPEN
                            && order.status() != BrokerOrderStatus.PARTIALLY_FILLED)
                    || order.quantity() <= order.filledQuantity()) continue;

            try {
                if (audit.hasRecentEvent(
                        ENTRY_EXPIRY_CANCEL_REQUEST, "BROKER_ORDER", order.orderId(), retryCutoff))
                    continue;
                audit.record(
                        ENTRY_EXPIRY_CANCEL_REQUEST,
                        "BROKER_ORDER",
                        order.orderId(),
                        "Automated entry expired. Remaining quantity="
                                + (order.quantity() - order.filledQuantity()));
                // Reconcile the final status and any late fills from the next Kite snapshot.
                provider.cancel(order.orderId());
            } catch (RuntimeException error) {
                audit.record(
                        "AUTOMATED_ENTRY_EXPIRY_CANCEL_FAILED",
                        "BROKER_ORDER",
                        order.orderId(),
                        error.getMessage());
            }
        }
    }

    @Transactional(readOnly = true)
    public List<BrokerOrderResponse> trackedOrders() {
        return requests.findAll().stream().map(ExecutionRequestEntity::response).toList();
    }

    @Transactional(readOnly = true)
    public PagedResponse<ExecutionOrderView> trackedOrdersPage(int days, int page, int pageSize) {
        int safeDays = Math.max(1, Math.min(days, 7));
        int safePage = Math.max(0, page);
        int safePageSize = Math.max(1, Math.min(pageSize, 50));
        OffsetDateTime cutoff =
                OffsetDateTime.now(ZoneOffset.ofHoursMinutes(5, 30)).minusDays(safeDays);
        return PagedResponse.from(
                requests.findByCreatedAtGreaterThanEqualOrderByCreatedAtDesc(
                        cutoff, PageRequest.of(safePage, safePageSize)),
                ExecutionRequestEntity::view);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ExecutionOrderHistoryPage trackedOrderHistoryPage(
            int days, int page, int pageSize, LocalDate date) {
        var window = TradingHistoryWindow.of(date, days);
        var source =
                requests
                        .findByProtectiveFalseAndCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtDescIdAsc(
                                window.start(),
                                window.end(),
                                PageRequest.of(Math.max(0, page), Math.clamp(pageSize, 1, 50)));
        return new ExecutionOrderHistoryPage(
                PagedResponse.from(
                        source,
                        entry ->
                                entry.history(
                                        requests.findByParentOrderIdAndExitRole(
                                                        entry.orderId(), "STOP")
                                                .orElse(null),
                                        requests.findByParentOrderIdAndExitRole(
                                                        entry.orderId(), "TARGET")
                                                .orElse(null))),
                requests.sumRealisedPnlForEntries(window.start(), window.end()));
    }

    @Transactional(readOnly = true)
    public List<ExecutionOrderEventView> events(String orderId) {
        requireTracked(orderId);
        return events.findByOrderIdOrderByObservedAtDesc(orderId).stream()
                .map(ExecutionOrderEventEntity::view)
                .toList();
    }

    private void requireLive() {
        if (safety.state().killSwitchEnabled())
            throw new IllegalStateException(
                    "Kill switch is enabled; broker order routing is blocked");
        if (profiles.current().mode() != TradingMode.LIVE) {
            throw new IllegalStateException(
                    "Broker order routing requires explicit LIVE trading mode; current mode is"
                            + " PAPER/DRY_RUN");
        }
        if (!liveExecutionProperties.isEnabled()) {
            throw new IllegalStateException(
                    "LIVE_EXECUTION_ENABLED must be true for broker order routing");
        }
    }

    private void validateRequest(BrokerOrderRequest request) {
        if (request == null
                || request.symbol() == null
                || request.symbol().isBlank()
                || request.side() == null
                || request.quantity() <= 0) {
            throw new IllegalArgumentException("Symbol, side and positive quantity are required");
        }
        String orderType =
                request.orderType() == null ? "" : request.orderType().trim().toUpperCase();
        if (!List.of("MARKET", "LIMIT", "SL", "SL-M").contains(orderType)) {
            throw new IllegalArgumentException("Unsupported order type");
        }
        if (("LIMIT".equals(orderType) || "SL".equals(orderType))
                && (request.price() == null || request.price().signum() <= 0)) {
            throw new IllegalArgumentException("A positive price is required for this order type");
        }
        if (("SL".equals(orderType) || "SL-M".equals(orderType))
                && (request.triggerPrice() == null || request.triggerPrice().signum() <= 0)) {
            throw new IllegalArgumentException(
                    "A positive trigger price is required for this order type");
        }
    }

    private void validateRisk(BrokerOrderRequest request) {
        if (request.price() == null
                || request.price().signum() <= 0
                || request.stopPrice() == null
                || request.stopPrice().signum() <= 0) {
            throw new IllegalArgumentException(
                    "A positive expected entry price and stop price are required for risk"
                            + " validation");
        }
        OrderPreview preview =
                previews.previewLive(
                        new ExecutionPreviewService.OrderRequest(
                                request.symbol(),
                                request.side(),
                                request.price(),
                                request.stopPrice(),
                                request.quantity()));
        if (!preview.allowed()) {
            throw new IllegalStateException(
                    "Order blocked by risk controls: " + String.join("; ", preview.reasons()));
        }
    }

    private void validateProtectiveRequest(BrokerOrderRequest request) {
        if (request == null
                || request.symbol() == null
                || request.symbol().isBlank()
                || request.side() == null
                || request.quantity() <= 0
                || request.triggerPrice() == null
                || request.triggerPrice().signum() <= 0
                || request.stopPrice() == null
                || request.stopPrice().signum() <= 0
                || !"SL-M".equalsIgnoreCase(request.orderType())) {
            throw new IllegalArgumentException(
                    "A protective SL-M order requires symbol, side, quantity and positive trigger"
                            + " price");
        }
    }

    private void validateTargetRequest(BrokerOrderRequest request) {
        if (request == null
                || request.symbol() == null
                || request.symbol().isBlank()
                || request.side() == null
                || request.quantity() <= 0
                || request.price() == null
                || request.price().signum() <= 0
                || !"LIMIT".equalsIgnoreCase(request.orderType())) {
            throw new IllegalArgumentException(
                    "A target LIMIT order requires symbol, side, quantity and positive price");
        }
    }

    private void requireLiveForProtective() {
        if (profiles.current().mode() != TradingMode.LIVE) {
            throw new IllegalStateException(
                    "Protective broker orders require explicit LIVE trading mode");
        }
        if (!providerRoutingEnabled())
            throw new IllegalStateException("Kite order routing is disabled");
    }

    private boolean providerRoutingEnabled() {
        return kiteProperties.isOrderRoutingEnabled();
    }

    private ExecutionRequestEntity requireTracked(String orderId) {
        if (orderId == null || orderId.isBlank())
            throw new IllegalArgumentException("Order id is required");
        return requests.findByOrderId(orderId)
                .orElseThrow(
                        () ->
                                new IllegalArgumentException(
                                        "Order is not tracked by this application"));
    }

    private List<ExecutionRequestEntity> reconciliationCandidates() {
        Map<String, ExecutionRequestEntity> candidates = new LinkedHashMap<>();
        requests.findByStatusIn(UNRESOLVED).stream()
                .filter(item -> item.orderId() != null)
                .forEach(item -> candidates.put(item.orderId(), item));
        // A filled entry may still need exit protection or fill reconciliation after a restart.
        for (ExecutionRequestEntity entry :
                requests.findByProtectiveFalseAndStatusIn(
                        List.of("COMPLETE", "PARTIALLY_FILLED", "CANCELLED", "UNKNOWN"))) {
            if (entry.orderId() == null || entry.filledQuantity() <= 0) continue;
            boolean missingProtection =
                    requests.findByParentOrderIdAndExitRole(entry.orderId(), "STOP").isEmpty()
                            || requests.findByParentOrderIdAndExitRole(entry.orderId(), "TARGET")
                                    .isEmpty();
            boolean outcomeIncomplete =
                    entry.realisedPnl() == null
                            || (entry.filledQuantity() > 0
                                    && entry.exitFilledQuantity() < entry.filledQuantity());
            if (entry.hasProtectionIncident() || missingProtection || outcomeIncomplete)
                candidates.put(entry.orderId(), entry);
        }
        return List.copyOf(candidates.values());
    }

    private void recoverPriorSessionProtection(
            List<ExecutionRequestEntity> candidates,
            KiteOrderExecutionProvider.OrderBookSnapshot snapshot) {
        OffsetDateTime dayStart = LocalDate.now(INDIA).atStartOfDay(INDIA).toOffsetDateTime();
        var incidents =
                candidates.stream()
                        .filter(entry -> priorProtectionIncident(entry, dayStart, snapshot))
                        .toList();
        if (incidents.isEmpty()) return;

        var working = snapshot.orders().values().stream().filter(this::workingOrder).toList();
        if (working.stream().anyMatch(order -> order.symbol() == null || order.symbol().isBlank()))
            return;

        Set<String> blockedSymbols =
                working.stream()
                        .map(order -> order.symbol().toUpperCase(Locale.ROOT))
                        .collect(Collectors.toSet());
        requests.findByStatusIn(UNRESOLVED).stream()
                .map(order -> order.symbol().toUpperCase(Locale.ROOT))
                .forEach(blockedSymbols::add);
        incidents =
                incidents.stream()
                        .filter(
                                entry ->
                                        !blockedSymbols.contains(
                                                entry.symbol().toUpperCase(Locale.ROOT)))
                        .toList();
        if (incidents.isEmpty()) return;

        provider.positions().stream()
                .filter(BrokerPosition::open)
                .map(position -> position.symbol().toUpperCase(Locale.ROOT))
                .forEach(blockedSymbols::add);
        var flat =
                incidents.stream()
                        .filter(
                                entry ->
                                        !blockedSymbols.contains(
                                                entry.symbol().toUpperCase(Locale.ROOT)))
                        .toList();
        if (flat.isEmpty()) return;

        // An equity position carried overnight can appear in holdings.
        boolean checkedHoldings = flat.stream().anyMatch(this::exitUnconfirmed);
        Set<String> holdings =
                checkedHoldings
                        ? provider.holdingSymbols().stream()
                                .map(symbol -> symbol.toUpperCase(Locale.ROOT))
                                .collect(Collectors.toSet())
                        : Set.of();

        for (ExecutionRequestEntity incident : flat) {
            reconciliationTransaction.executeWithoutResult(
                    transaction -> {
                        var entry = requests.findByOrderId(incident.orderId()).orElse(null);
                        if (entry == null || !priorProtectionIncident(entry, dayStart, snapshot))
                            return;
                        String symbol = entry.symbol().toUpperCase(Locale.ROOT);
                        if (blockedSymbols.contains(symbol)
                                || requests.existsBySymbolAndStatusIn(symbol, UNRESOLVED)
                                || (exitUnconfirmed(entry)
                                        && (!checkedHoldings || holdings.contains(symbol)))) return;
                        clearProtectionIncident(
                                entry,
                                symbol
                                        + ": prior-session incident verified against current Kite"
                                        + " orders and exposure");
                    });
        }
    }

    private boolean priorProtectionIncident(
            ExecutionRequestEntity entry,
            OffsetDateTime dayStart,
            KiteOrderExecutionProvider.OrderBookSnapshot snapshot) {
        return entry.hasProtectionIncident()
                && !entry.protective()
                && !mayStillFill(entry)
                && entry.filledQuantity() > 0
                && !entry.symbol().isBlank()
                && (entry.exchange() == null || "NSE".equalsIgnoreCase(entry.exchange()))
                && (entry.product() == null || "MIS".equalsIgnoreCase(entry.product()))
                && entry.createdAt().isBefore(dayStart)
                && !snapshot.orders().containsKey(entry.orderId());
    }

    private boolean exitUnconfirmed(ExecutionRequestEntity entry) {
        return entry.exitFilledQuantity() < entry.filledQuantity();
    }

    private void reconcileSessionExits(
            List<ExecutionRequestEntity> candidates,
            KiteOrderExecutionProvider.OrderBookSnapshot snapshot,
            Map<String, BrokerOrderResponse> observed) {
        Set<String> bought = filledSymbols(snapshot, OrderSide.BUY);
        Set<String> sold = filledSymbols(snapshot, OrderSide.SELL);
        List<ExecutionRequestEntity> entries =
                candidates.stream()
                        .filter(
                                entry ->
                                        !entry.protective()
                                                && "MIS".equalsIgnoreCase(entry.product())
                                                && entry.exchange() != null
                                                && !entry.exchange().isBlank())
                        .filter(
                                entry ->
                                        observed.containsKey(entry.orderId())
                                                && observed.get(entry.orderId()).filledQuantity()
                                                        > entry.exitFilledQuantity())
                        .filter(
                                entry ->
                                        ("BUY".equals(entry.side()) ? sold : bought)
                                                .contains(entry.symbol()))
                        .toList();
        if (entries.isEmpty()) return;

        var sessionTrades = provider.sessionTrades();
        var tradeQuantities =
                sessionTrades.stream()
                        .map(KiteOrderExecutionProvider.SessionTrade::fill)
                        .collect(
                                Collectors.groupingBy(
                                        BrokerTrade::orderId,
                                        Collectors.summingLong(BrokerTrade::quantity)));
        var incompleteSymbols =
                snapshot.orders().values().stream()
                        .filter(
                                order ->
                                        order.filledQuantity()
                                                != tradeQuantities.getOrDefault(
                                                        order.orderId(), 0L))
                        .map(BrokerOrderResponse::symbol)
                        .collect(Collectors.toSet());
        var positions = provider.positions();
        for (ExecutionRequestEntity entry : entries) {
            if (incompleteSymbols.contains(entry.symbol())) continue;
            List<BrokerTrade> fills =
                    sessionTrades.stream()
                            .filter(
                                    trade ->
                                            entry.exchange().equalsIgnoreCase(trade.exchange())
                                                    && entry.product()
                                                            .equalsIgnoreCase(trade.product())
                                                    && entry.symbol()
                                                            .equalsIgnoreCase(
                                                                    trade.fill().symbol()))
                            .map(KiteOrderExecutionProvider.SessionTrade::fill)
                            .toList();
            long net =
                    positions.stream()
                            .filter(
                                    position ->
                                            entry.exchange().equalsIgnoreCase(position.exchange())
                                                    && entry.product()
                                                            .equalsIgnoreCase(position.product())
                                                    && entry.symbol()
                                                            .equalsIgnoreCase(position.symbol()))
                            .mapToLong(BrokerPosition::quantity)
                            .sum();
            long tradeNet =
                    fills.stream()
                            .mapToLong(
                                    fill ->
                                            fill.side() == OrderSide.BUY
                                                    ? fill.quantity()
                                                    : -fill.quantity())
                            .sum();
            if (tradeNet != net) continue;
            var matches =
                    SessionExitMatcher.match(fills).stream()
                            .filter(match -> entry.orderId().equals(match.entry().orderId()))
                            .toList();
            if (!matches.isEmpty()) {
                reconciliationTransaction.executeWithoutResult(
                        transaction ->
                                recordSessionExits(requireTracked(entry.orderId()), matches));
            }
        }
    }

    private Set<String> filledSymbols(
            KiteOrderExecutionProvider.OrderBookSnapshot snapshot, OrderSide side) {
        return snapshot.orders().values().stream()
                .filter(order -> order.side() == side && order.filledQuantity() > 0)
                .map(BrokerOrderResponse::symbol)
                .collect(Collectors.toSet());
    }

    private void recordSessionExits(
            ExecutionRequestEntity entry, List<SessionExitMatcher.Match> matches) {
        Set<String> exitOrderIds =
                matches.stream()
                        .map(match -> match.exit().orderId())
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> sources = new LinkedHashSet<>();
        for (String exitId : exitOrderIds) {
            ExecutionRequestEntity exit = requests.findByOrderId(exitId).orElse(null);
            if (exit == null) sources.add("EXTERNAL_EXIT_FILLS");
            else if ("SQUARE_OFF".equals(exit.exitRole())) sources.add("SQUARE_OFF_FILLS");
            else if (entry.orderId().equals(exit.parentOrderId())) sources.add("TRADE_FILLS");
            else return;
        }
        if (sources.equals(Set.of("TRADE_FILLS")))
            return; // Regular linked exits have their own reconciler.
        var result =
                ExecutionPnlCalculator.calculate(
                        OrderSide.valueOf(entry.side()),
                        matches.stream().map(SessionExitMatcher.Match::matchedEntry).toList(),
                        matches.stream().map(SessionExitMatcher.Match::matchedExit).toList());
        if (result == null
                || result.matchedQuantity() <= entry.exitFilledQuantity()
                || result.matchedQuantity() > entry.filledQuantity()) return;

        upsertTrades(
                matches.stream()
                        .flatMap(match -> Stream.of(match.entry(), match.exit()))
                        .distinct()
                        .toList());
        String source = sources.size() == 1 ? sources.iterator().next() : "MIXED_EXIT_FILLS";
        entry.updateOutcome(result, entry.brokerRealisedPnl(), source, OffsetDateTime.now());
        requests.save(entry);
        audit.record(
                "BROKER_EXTERNAL_EXIT_RECONCILED",
                "BROKER_ORDER",
                entry.orderId(),
                "source="
                        + source
                        + ", quantity="
                        + result.matchedQuantity()
                        + ", exitOrderIds="
                        + String.join(",", exitOrderIds));
    }

    /** Reconciles local fill P&L and the broker day-position snapshot separately. */
    private void reconcileOutcome(String parentOrderId) {
        if (parentOrderId == null || parentOrderId.isBlank()) return;
        ExecutionRequestEntity parent = requests.findByOrderId(parentOrderId).orElse(null);
        if (parent == null
                || parent.protective()
                || List.of("EXTERNAL_EXIT_FILLS", "SQUARE_OFF_FILLS", "MIXED_EXIT_FILLS")
                        .contains(parent.pnlSource() == null ? "" : parent.pnlSource())) return;
        ExecutionRequestEntity stop =
                requests.findByParentOrderIdAndExitRole(parentOrderId, "STOP").orElse(null);
        ExecutionRequestEntity target =
                requests.findByParentOrderIdAndExitRole(parentOrderId, "TARGET").orElse(null);
        if (stop != null && stop.awaitingBrokerOrder()) stop = null;
        if (target != null && target.awaitingBrokerOrder()) target = null;
        if (stop == null && target == null) return;

        if ((stop == null || stop.filledQuantity() <= 0)
                && (target == null || target.filledQuantity() <= 0)) return;

        try {
            List<BrokerTrade> entryTrades = reconciledFills(parent);
            List<BrokerTrade> exitTrades = new ArrayList<>();
            if (stop != null) exitTrades.addAll(reconciledFills(stop));
            if (target != null) exitTrades.addAll(reconciledFills(target));
            if (entryTrades.isEmpty() || exitTrades.isEmpty()) return;

            ExecutionPnlCalculator.Result result =
                    ExecutionPnlCalculator.calculate(
                            OrderSide.valueOf(parent.side()), entryTrades, exitTrades);
            if (result == null
                    || (parent.exitFilledQuantity() == result.matchedQuantity()
                            && sameAmount(parent.realisedPnl(), result.realisedPnl()))) return;

            BigDecimal brokerPnl = null;
            String source = "TRADE_FILLS";
            try {
                brokerPnl =
                        provider.dayPositions().stream()
                                .filter(
                                        position ->
                                                parent.symbol().equalsIgnoreCase(position.symbol()))
                                .filter(
                                        position ->
                                                parent.exchange() == null
                                                        || parent.exchange().isBlank()
                                                        || parent.exchange()
                                                                .equalsIgnoreCase(
                                                                        position.exchange()))
                                .filter(
                                        position ->
                                                parent.product() == null
                                                        || parent.product().isBlank()
                                                        || parent.product()
                                                                .equalsIgnoreCase(
                                                                        position.product()))
                                .map(BrokerDayPosition::realisedPnl)
                                .filter(value -> value != null)
                                .findFirst()
                                .orElse(null);
                if (brokerPnl != null) source = "BROKER_POSITION";
            } catch (RuntimeException brokerError) {
                audit.record(
                        "BROKER_PNL_RECONCILIATION_FAILED",
                        "BROKER_ORDER",
                        parent.orderId(),
                        brokerError.getMessage());
            }
            OffsetDateTime observedAt = OffsetDateTime.now(ZoneOffset.ofHoursMinutes(5, 30));
            parent.updateOutcome(result, brokerPnl, source, observedAt);
            requests.save(parent);
            audit.record(
                    "BROKER_ORDER_PNL_RECONCILED",
                    "BROKER_ORDER",
                    parent.orderId(),
                    "exitQuantity="
                            + result.matchedQuantity()
                            + ", exitAveragePrice="
                            + result.exitAveragePrice()
                            + ", realisedPnl="
                            + result.realisedPnl()
                            + ", source="
                            + source);
        } catch (RuntimeException error) {
            // P&L display is best effort; it must never stop protective-order polling.
            audit.record(
                    "BROKER_PNL_RECONCILIATION_FAILED",
                    "BROKER_ORDER",
                    parent.orderId(),
                    error.getMessage());
        }
    }

    private boolean sameAmount(BigDecimal first, BigDecimal second) {
        return first == null ? second == null : second != null && first.compareTo(second) == 0;
    }

    private List<BrokerTrade> reconciledFills(ExecutionRequestEntity order) {
        if (order.orderId() == null || order.filledQuantity() <= 0) return List.of();
        List<BrokerTrade> recorded =
                trades.findByOrderIdOrderByFillTimestampAsc(order.orderId()).stream()
                        .map(ExecutionTradeEntity::view)
                        .toList();
        if (recorded.stream().mapToLong(BrokerTrade::quantity).sum() >= order.filledQuantity()) {
            return recorded;
        }
        upsertTrades(provider.trades(order.orderId()));
        return trades.findByOrderIdOrderByFillTimestampAsc(order.orderId()).stream()
                .map(ExecutionTradeEntity::view)
                .toList();
    }

    private void upsertTrades(List<BrokerTrade> brokerTrades) {
        if (brokerTrades == null) return;
        for (BrokerTrade trade : brokerTrades) {
            if (trade == null
                    || trade.tradeId() == null
                    || trade.tradeId().isBlank()
                    || trade.quantity() <= 0
                    || trade.averagePrice() == null) continue;
            ExecutionTradeEntity entity =
                    trades.findByTradeId(trade.tradeId())
                            .orElseGet(() -> ExecutionTradeEntity.from(trade));
            if (entity.tradeId().equals(trade.tradeId())) entity.apply(trade);
            trades.save(entity);
        }
    }

    private void ensureExitOrders(ExecutionRequestEntity parent, BrokerOrderResponse response) {
        if (response == null
                || response.filledQuantity() <= 0
                || (response.status() != BrokerOrderStatus.COMPLETE
                        && response.status() != BrokerOrderStatus.PARTIALLY_FILLED
                        && response.status() != BrokerOrderStatus.CANCELLED
                        && response.status() != BrokerOrderStatus.UNKNOWN)) return;
        long remainingQuantity = response.filledQuantity() - parent.exitFilledQuantity();
        if (remainingQuantity <= 0) return;
        if (parent.stopPrice() == null || parent.stopPrice().signum() <= 0) {
            failExitProtection(
                    parent.orderId(), "STOP", "Parent entry has no positive protective stop");
            return;
        }

        ExecutionRequestEntity stop =
                requests.findByParentOrderIdAndExitRole(parent.orderId(), "STOP").orElse(null);
        ExecutionRequestEntity target =
                requests.findByParentOrderIdAndExitRole(parent.orderId(), "TARGET").orElse(null);
        if ((stop != null && UNKNOWN.equals(stop.status()))
                || (target != null && UNKNOWN.equals(target.status()))) return;
        if (stop != null && "COMPLETE".equals(stop.status())) {
            reconcileExitPair(parent.orderId());
            return;
        }
        if (target != null && "COMPLETE".equals(target.status())) {
            reconcileExitPair(parent.orderId());
            return;
        }
        if (stop != null && failedExit(stop)) {
            failExitProtection(parent.orderId(), "STOP", exitFailureReason(stop));
            return;
        }
        if (target != null && failedExit(target)) {
            failExitProtection(parent.orderId(), "TARGET", exitFailureReason(target));
            return;
        }

        OrderSide exitSide = "BUY".equalsIgnoreCase(parent.side()) ? OrderSide.SELL : OrderSide.BUY;
        long stopQuantity = remainingQuantity + (stop == null ? 0 : stop.filledQuantity());
        long targetQuantity = remainingQuantity + (target == null ? 0 : target.filledQuantity());
        if (stop == null) {
            BrokerOrderRequest protective =
                    new BrokerOrderRequest(
                            parent.symbol(),
                            exitSide,
                            stopQuantity,
                            "SL-M",
                            null,
                            parent.stopPrice(),
                            parent.product(),
                            parent.exchange(),
                            "DAY",
                            parent.stopPrice());
            try {
                BrokerOrderResponse submitted =
                        placeProtective(
                                "PROTECTIVE-" + parent.orderId(), protective, parent.orderId());
                if (submitted.orderId() == null) return;
            } catch (RuntimeException error) {
                failExitProtection(parent.orderId(), "STOP", error.getMessage());
                return;
            }
        } else if (openExit(stop) && stop.quantity() != stopQuantity) {
            BrokerOrderRequest protective =
                    new BrokerOrderRequest(
                            parent.symbol(),
                            exitSide,
                            stopQuantity,
                            "SL-M",
                            null,
                            parent.stopPrice(),
                            parent.product(),
                            parent.exchange(),
                            "DAY",
                            parent.stopPrice());
            try {
                modifyProtective(stop.orderId(), protective);
            } catch (RuntimeException error) {
                failExitProtection(parent.orderId(), "STOP", error.getMessage());
                return;
            }
        }

        target = requests.findByParentOrderIdAndExitRole(parent.orderId(), "TARGET").orElse(null);
        if (target == null) {
            try {
                placeTarget(
                        "TARGET-" + parent.orderId(),
                        targetRequest(parent, response, exitSide, targetQuantity),
                        parent.orderId());
            } catch (RuntimeException error) {
                failExitProtection(parent.orderId(), "TARGET", error.getMessage());
                return;
            }
        } else if (openExit(target) && target.quantity() != targetQuantity) {
            try {
                modifyTarget(
                        target.orderId(),
                        targetRequest(parent, response, exitSide, targetQuantity));
            } catch (RuntimeException error) {
                failExitProtection(parent.orderId(), "TARGET", error.getMessage());
                return;
            }
        }
        reconcileExitPair(parent.orderId());
    }

    private BrokerOrderRequest targetRequest(
            ExecutionRequestEntity parent,
            BrokerOrderResponse response,
            OrderSide exitSide,
            long quantity) {
        BigDecimal entry =
                response.averagePrice() != null && response.averagePrice().signum() > 0
                        ? response.averagePrice()
                        : parent.price();
        BigDecimal stop = parent.stopPrice();
        if (entry == null || entry.signum() <= 0 || stop == null || stop.signum() <= 0) {
            throw new IllegalStateException(
                    "A filled entry and protective stop are required before placing target");
        }
        BigDecimal risk = entry.subtract(stop).abs();
        BigDecimal rawTarget =
                "BUY".equalsIgnoreCase(parent.side())
                        ? entry.add(risk.multiply(automationProperties.getTargetRiskReward()))
                        : entry.subtract(risk.multiply(automationProperties.getTargetRiskReward()));
        BigDecimal target = alignTarget(parent, rawTarget);
        if (target.signum() <= 0
                || ("BUY".equalsIgnoreCase(parent.side()) && target.compareTo(entry) <= 0)
                || ("SELL".equalsIgnoreCase(parent.side()) && target.compareTo(entry) >= 0)) {
            throw new IllegalStateException(
                    "Calculated target is not on the profitable side of the filled entry");
        }
        return new BrokerOrderRequest(
                parent.symbol(),
                exitSide,
                quantity,
                "LIMIT",
                target,
                null,
                parent.product(),
                parent.exchange(),
                "DAY",
                null);
    }

    private BigDecimal alignTarget(ExecutionRequestEntity parent, BigDecimal rawTarget) {
        BigDecimal tick =
                instruments
                        .findById("ZERODHA_KITE:" + parent.exchange() + ":" + parent.symbol())
                        .map(item -> item.getTickSize())
                        .orElse(new BigDecimal("0.01"));
        if (tick == null || tick.signum() <= 0) return rawTarget.setScale(2, RoundingMode.HALF_UP);
        RoundingMode rounding =
                "BUY".equalsIgnoreCase(parent.side()) ? RoundingMode.DOWN : RoundingMode.UP;
        return rawTarget.divide(tick, 0, rounding).multiply(tick).stripTrailingZeros();
    }

    private void reconcileExitPair(String parentOrderId) {
        if (parentOrderId == null || parentOrderId.isBlank()) return;
        ExecutionRequestEntity stop =
                requests.findByParentOrderIdAndExitRole(parentOrderId, "STOP").orElse(null);
        ExecutionRequestEntity target =
                requests.findByParentOrderIdAndExitRole(parentOrderId, "TARGET").orElse(null);
        if (stop == null
                || target == null
                || UNKNOWN.equals(stop.status())
                || UNKNOWN.equals(target.status())) return;

        if ("COMPLETE".equals(stop.status())) {
            cancelExitIfOpen(target, "Protective stop filled");
            return;
        }
        if ("COMPLETE".equals(target.status())) {
            cancelExitIfOpen(stop, "Target filled");
            return;
        }
        if (failedExit(stop)) {
            failExitProtection(parentOrderId, "STOP", exitFailureReason(stop));
            return;
        }
        if (failedExit(target)) {
            failExitProtection(parentOrderId, "TARGET", exitFailureReason(target));
        }
    }

    private boolean cancelExitsForClosedEntry(ExecutionRequestEntity entry) {
        if (entry == null
                || entry.filledQuantity() <= 0
                || entry.exitFilledQuantity() < entry.filledQuantity()
                || mayStillFill(entry)) return false;
        for (String role : List.of("STOP", "TARGET")) {
            cancelExitIfOpen(
                    requests.findByParentOrderIdAndExitRole(entry.orderId(), role).orElse(null),
                    "Position exit confirmed by Kite fills");
        }
        return true;
    }

    private void cancelExitIfOpen(ExecutionRequestEntity exit, String reason) {
        if (!openExit(exit)) return;
        try {
            audit.record("EXIT_CANCEL_INTENT", "BROKER_ORDER", exit.orderId(), reason);
            provider.cancel(exit.orderId());
            audit.record("EXIT_OCO_CANCEL_REQUESTED", "BROKER_ORDER", exit.orderId(), reason);
        } catch (RuntimeException error) {
            audit.record(
                    "EXIT_OCO_CANCEL_FAILED", "BROKER_ORDER", exit.orderId(), error.getMessage());
        }
    }

    private boolean openExit(ExecutionRequestEntity request) {
        return request != null
                && List.of("PENDING", "OPEN", "PARTIALLY_FILLED").contains(request.status());
    }

    private boolean failedExit(ExecutionRequestEntity request) {
        return request != null && List.of("REJECTED", "CANCELLED").contains(request.status());
    }

    private void submitSessionSquareOffs(
            List<BrokerPosition> positions, Set<String> blockedSymbols) {
        for (BrokerPosition position : positions) {
            String symbol = position.symbol().toUpperCase(Locale.ROOT);
            if (blockedSymbols.contains(symbol)
                    || requests.existsBySymbolAndStatusIn(
                            symbol, List.of("PENDING", "OPEN", "PARTIALLY_FILLED", UNKNOWN)))
                continue;
            if (exitLimitReached(symbol)) {
                LOG.error(
                        "Square-off paused for {} after repeated exit orders. Verify it in Kite.",
                        symbol);
                continue;
            }

            BrokerOrderRequest request =
                    new BrokerOrderRequest(
                            symbol,
                            position.quantity() < 0 ? OrderSide.BUY : OrderSide.SELL,
                            Math.abs(position.quantity()),
                            "MARKET",
                            null,
                            null,
                            position.product(),
                            position.exchange(),
                            "DAY",
                            null);
            String key = "SQUARE-OFF-" + UUID.randomUUID();
            var response =
                    submit(
                            request,
                            pending -> ExecutionRequestEntity.fromSquareOff(key, request, pending));
            if (response.status() == BrokerOrderStatus.REJECTED) {
                audit.record(
                        "SESSION_SQUARE_OFF_REJECTED",
                        "TRADING_SAFETY",
                        symbol,
                        response.message());
            }
        }
    }

    private void refreshProtectionIncident(ExecutionRequestEntity entry) {
        if (openExit(entry) || UNKNOWN.equals(entry.status())) return;
        ExecutionRequestEntity stop =
                requests.findByParentOrderIdAndExitRole(entry.orderId(), "STOP").orElse(null);
        ExecutionRequestEntity target =
                requests.findByParentOrderIdAndExitRole(entry.orderId(), "TARGET").orElse(null);
        if (!mayStillFill(stop) && !mayStillFill(target) && brokerNetQuantity(entry) == 0) {
            clearProtectionIncident(entry);
        }
    }

    private long brokerNetQuantity(ExecutionRequestEntity entry) {
        String exchange = entry.exchange() == null ? "NSE" : entry.exchange();
        String product = entry.product() == null ? "MIS" : entry.product();
        return provider.positions().stream()
                .filter(position -> entry.symbol().equalsIgnoreCase(position.symbol()))
                .filter(position -> exchange.equalsIgnoreCase(position.exchange()))
                .filter(position -> product.equalsIgnoreCase(position.product()))
                .mapToLong(BrokerPosition::quantity)
                .sum();
    }

    private String exitFailureReason(ExecutionRequestEntity exit) {
        String brokerReason = exit.response().message();
        return exit.exitRole()
                + " order "
                + exit.orderId()
                + " is "
                + exit.status()
                + ": "
                + (brokerReason == null || brokerReason.isBlank()
                        ? "Broker did not provide a reason"
                        : brokerReason);
    }

    private void failExitProtection(String parentOrderId, String exitRole, String reason) {
        ExecutionRequestEntity entry = requireTracked(parentOrderId);
        ExecutionRequestEntity stop =
                requests.findByParentOrderIdAndExitRole(parentOrderId, "STOP").orElse(null);
        ExecutionRequestEntity target =
                requests.findByParentOrderIdAndExitRole(parentOrderId, "TARGET").orElse(null);
        String incident = "exitRole=" + exitRole + ", " + reason;

        long netQuantity;
        try {
            netQuantity = brokerNetQuantity(entry);
        } catch (RuntimeException error) {
            recordProtectionIncident(entry, incident + "; Kite position could not be verified");
            LOG.warn("Unable to verify Kite position for entry {}", parentOrderId, error);
            return;
        }

        if (netQuantity == 0 && !openExit(entry) && !UNKNOWN.equals(entry.status())) {
            cancelExitIfOpen(stop, "Broker position is flat");
            cancelExitIfOpen(target, "Broker position is flat");
            if (!mayStillFill(stop) && !mayStillFill(target)) {
                clearProtectionIncident(entry);
                return;
            }
        }
        if ("TARGET".equals(exitRole)
                && netQuantity != 0
                && stop != null
                && "OPEN".equals(stop.status())
                && stop.quantity() - stop.filledQuantity() == Math.abs(netQuantity)
                && (netQuantity > 0 ? "SELL" : "BUY").equals(stop.side())) {
            clearProtectionIncident(entry);
            return;
        }

        recordProtectionIncident(entry, incident);
    }

    private boolean mayStillFill(ExecutionRequestEntity order) {
        return order != null && (openExit(order) || UNKNOWN.equals(order.status()));
    }

    private void recordProtectionIncident(ExecutionRequestEntity entry, String incident) {
        if (!entry.updateProtectionIncident(incident)) return;
        requests.save(entry);
        audit.record("PROTECTIVE_ORDER_FAILED", "BROKER_ORDER", entry.orderId(), incident);
    }

    private void clearProtectionIncident(ExecutionRequestEntity entry) {
        clearProtectionIncident(entry, entry.symbol());
    }

    private void clearProtectionIncident(ExecutionRequestEntity entry, String details) {
        if (!entry.updateProtectionIncident(null)) return;
        requests.save(entry);
        audit.record("EXIT_PROTECTION_RESOLVED", "BROKER_ORDER", entry.orderId(), details);
    }

    private BrokerOrderResponse persist(BrokerOrderResponse response, String eventType) {
        ExecutionRequestEntity request = requests.findByOrderId(response.orderId()).orElse(null);
        if (request != null) {
            request.apply(response);
            requests.save(request);
        }
        events.save(ExecutionOrderEventEntity.from(response));
        audit.record(
                eventType,
                "BROKER_ORDER",
                response.orderId(),
                "status="
                        + response.status()
                        + ", filledQuantity="
                        + response.filledQuantity()
                        + ", averagePrice="
                        + response.averagePrice()
                        + (response.message() == null || response.message().isBlank()
                                ? ""
                                : ", brokerMessage=" + response.message()));
        return response;
    }
}
