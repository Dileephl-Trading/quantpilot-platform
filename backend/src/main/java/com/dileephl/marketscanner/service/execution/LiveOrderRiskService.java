package com.dileephl.marketscanner.service.execution;

import com.dileephl.marketscanner.dto.BrokerOrderRequest;
import com.dileephl.marketscanner.dto.BrokerPosition;
import com.dileephl.marketscanner.entity.ExecutionRequestEntity;
import com.dileephl.marketscanner.integration.execution.OrderExecutionProvider;
import com.dileephl.marketscanner.model.TradingProfile;
import com.dileephl.marketscanner.repository.ExecutionRequestRepository;
import com.dileephl.marketscanner.service.TradingProfileService;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** Checks live entries against tracked submissions and broker positions. */
@Service
public class LiveOrderRiskService {

    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final List<String> COUNTED_STATUSES =
            List.of("PENDING", "OPEN", "PARTIALLY_FILLED", "COMPLETE", "UNKNOWN");

    private final TradingProfileService profiles;
    private final ExecutionRequestRepository requests;
    private final OrderExecutionProvider provider;

    public LiveOrderRiskService(
            TradingProfileService profiles,
            ExecutionRequestRepository requests,
            OrderExecutionProvider provider) {
        this.profiles = profiles;
        this.requests = requests;
        this.provider = provider;
    }

    /** Serializes the risk evaluation within this process. */
    public synchronized RiskCheck verify(BrokerOrderRequest request, OffsetDateTime now) {
        TradingProfile profile = profiles.currentForRiskDecision();
        List<String> reasons = new ArrayList<>();
        if (request == null
                || request.symbol() == null
                || request.symbol().isBlank()
                || request.side() == null
                || request.quantity() <= 0) {
            return new RiskCheck(
                    false,
                    List.of("Symbol, side and positive quantity are required"),
                    BigDecimal.ZERO,
                    0,
                    0);
        }

        String symbol = request.symbol().trim().toUpperCase(Locale.ROOT);
        if (requests.existsBySymbolAndProtectionIncidentIsNotNull(symbol)) {
            reasons.add("An unresolved exit-protection incident blocks new entries for " + symbol);
        }
        OffsetDateTime start = startOfDay(now == null ? OffsetDateTime.now(INDIA) : now);
        List<ExecutionRequestEntity> today =
                requests.findByCreatedAtGreaterThanEqualOrderByCreatedAtDesc(start);
        List<ExecutionRequestEntity> entryRequests =
                today.stream()
                        .filter(item -> !item.protective())
                        .filter(item -> COUNTED_STATUSES.contains(item.status()))
                        .toList();

        if (entryRequests.size() >= profile.maxTradesPerDay()) {
            reasons.add("Maximum live trades per day has already been reached");
        }

        List<BrokerPosition> positions =
                provider.positions().stream()
                        .filter(BrokerPosition::open)
                        // Net positions for other products (for example CNC holdings)
                        // must not consume this intraday MIS profile's position slots.
                        .filter(
                                position ->
                                        profile.product() == null
                                                || profile.product().isBlank()
                                                || profile.product()
                                                        .equalsIgnoreCase(position.product()))
                        .filter(
                                position ->
                                        profile.exchange() == null
                                                || profile.exchange().isBlank()
                                                || profile.exchange()
                                                        .equalsIgnoreCase(position.exchange()))
                        .toList();
        // A working entry and an open position in different symbols each use a slot.
        Set<String> occupiedSymbols =
                requests.findByStatusIn(List.of("PENDING", "OPEN", "PARTIALLY_FILLED")).stream()
                        .filter(item -> !item.protective())
                        .map(item -> item.symbol().toUpperCase(Locale.ROOT))
                        .collect(Collectors.toCollection(HashSet::new));
        positions.stream()
                .map(position -> position.symbol().toUpperCase(Locale.ROOT))
                .forEach(occupiedSymbols::add);
        long occupiedSlots = occupiedSymbols.size();
        if (occupiedSlots >= profile.maxOpenPositions()) {
            reasons.add("Maximum live open positions has been reached");
        }
        if (positions.stream().anyMatch(position -> symbol.equalsIgnoreCase(position.symbol()))) {
            reasons.add("A live position already exists for " + symbol);
        }
        if (requests.existsBySymbolAndStatusIn(
                symbol, List.of("PENDING", "OPEN", "PARTIALLY_FILLED"))) {
            reasons.add("An active entry order already exists for " + symbol);
        }

        requests.findTopBySymbolAndProtectiveFalseOrderByCreatedAtDesc(symbol)
                .ifPresent(
                        previous -> {
                            long elapsed =
                                    Math.max(
                                            0,
                                            Duration.between(
                                                            previous.createdAt(),
                                                            now == null
                                                                    ? OffsetDateTime.now(INDIA)
                                                                    : now)
                                                    .getSeconds());
                            if (elapsed < profile.cooldownSeconds()) {
                                reasons.add("Cooldown is active for " + symbol);
                            }
                        });
        requests.findByCreatedAtGreaterThanEqualOrderByCreatedAtDesc(start).stream()
                .filter(item -> !item.protective())
                .findFirst()
                .ifPresent(
                        previous -> {
                            long elapsed =
                                    Math.max(
                                            0,
                                            Duration.between(
                                                            previous.createdAt(),
                                                            now == null
                                                                    ? OffsetDateTime.now(INDIA)
                                                                    : now)
                                                    .getSeconds());
                            if (elapsed < profile.cooldownSeconds())
                                reasons.add("Global cooldown is active");
                        });

        BigDecimal proposedRisk = risk(request.price(), request.stopPrice(), request.quantity());
        if (proposedRisk.signum() <= 0) {
            reasons.add("A positive expected entry and protective stop are required");
        } else {
            BigDecimal reserved =
                    entryRequests.stream()
                            .map(this::reservedRisk)
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (reserved.add(proposedRisk).compareTo(profile.maxDailyLoss()) > 0) {
                reasons.add("This entry would exceed the remaining live daily risk reserve");
            }
            if (proposedRisk.compareTo(profile.maxLossPerTrade()) > 0) {
                reasons.add("Proposed risk exceeds the configured maximum loss per trade");
            }
        }
        return new RiskCheck(
                reasons.isEmpty(),
                List.copyOf(reasons),
                proposedRisk,
                entryRequests.size(),
                occupiedSlots);
    }

    private BigDecimal reservedRisk(ExecutionRequestEntity request) {
        BigDecimal planned = risk(request.price(), request.stopPrice(), request.quantity());
        // Slippage can take a closed trade past its planned loss.
        return request.realisedPnl() == null
                ? planned
                : planned.max(request.realisedPnl().negate());
    }

    private BigDecimal risk(BigDecimal entry, BigDecimal stop, long quantity) {
        if (entry == null
                || stop == null
                || entry.signum() <= 0
                || stop.signum() <= 0
                || quantity <= 0) {
            return BigDecimal.ZERO;
        }
        return entry.subtract(stop).abs().multiply(BigDecimal.valueOf(quantity));
    }

    private OffsetDateTime startOfDay(OffsetDateTime value) {
        ZonedDateTime local = value.toInstant().atZone(INDIA).toLocalDate().atStartOfDay(INDIA);
        return local.toOffsetDateTime();
    }

    public record RiskCheck(
            boolean allowed,
            List<String> reasons,
            BigDecimal proposedRisk,
            int tradesToday,
            long occupiedPositionSlots) {}
}
