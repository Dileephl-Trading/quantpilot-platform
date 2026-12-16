package com.dileephl.marketscanner.service.execution;

import com.dileephl.marketscanner.config.AutomatedExecutionProperties;
import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.config.LiveExecutionProperties;
import com.dileephl.marketscanner.dto.BrokerOrderRequest;
import com.dileephl.marketscanner.dto.BrokerOrderResponse;
import com.dileephl.marketscanner.dto.OrderPreview;
import com.dileephl.marketscanner.entity.AutomationSafetyStateEntity;
import com.dileephl.marketscanner.entity.MarketInstrumentEntity;
import com.dileephl.marketscanner.integration.zerodha.KiteOrderExecutionProvider;
import com.dileephl.marketscanner.model.BrokerOrderStatus;
import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.model.TradingMode;
import com.dileephl.marketscanner.model.TradingProfile;
import com.dileephl.marketscanner.repository.AutomationSafetyStateRepository;
import com.dileephl.marketscanner.repository.ExecutionRequestRepository;
import com.dileephl.marketscanner.repository.MarketInstrumentRepository;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.SignalEngine;
import com.dileephl.marketscanner.service.TradingProfileService;
import com.dileephl.marketscanner.service.audit.AuditTrailService;
import com.dileephl.marketscanner.service.live.SignalVerificationService;
import com.dileephl.marketscanner.service.zerodha.KiteAuthService;
import com.dileephl.marketscanner.util.IntradayTradeEconomics;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Collectors;

/** Verifies completed signals before allowing automated broker submission. */
@Service
public class AutomatedExecutionService {

    private static final ZoneOffset INDIA = ZoneOffset.ofHoursMinutes(5, 30);
    private static final List<String> OPEN_STATUSES =
            List.of("PENDING", "OPEN", "PARTIALLY_FILLED");

    private final AutomatedExecutionProperties properties;
    private final TradingProfileService profiles;
    private final MarketSessionService sessions;
    private final KiteConnectProperties kiteProperties;
    private final KiteAuthService auth;
    private final SafetyService safety;
    private final ExecutionPreviewService previews;
    private final BrokerOrderExecutionService execution;
    private final ExecutionRequestRepository requests;
    private final AutomationSafetyStateRepository safetyStates;
    private final AuditTrailService audit;
    private final LiveExecutionPreflightService preflight;
    private final LiveExecutionProperties liveExecutionProperties;
    private final SignalVerificationService verifications;
    private final MarketInstrumentRepository instruments;

    public AutomatedExecutionService(
            AutomatedExecutionProperties properties,
            TradingProfileService profiles,
            MarketSessionService sessions,
            KiteConnectProperties kiteProperties,
            KiteAuthService auth,
            SafetyService safety,
            ExecutionPreviewService previews,
            BrokerOrderExecutionService execution,
            ExecutionRequestRepository requests,
            AutomationSafetyStateRepository safetyStates,
            AuditTrailService audit,
            LiveExecutionPreflightService preflight,
            LiveExecutionProperties liveExecutionProperties,
            SignalVerificationService verifications,
            MarketInstrumentRepository instruments) {
        properties.validate();
        this.properties = properties;
        this.profiles = profiles;
        this.sessions = sessions;
        this.kiteProperties = kiteProperties;
        this.auth = auth;
        this.safety = safety;
        this.previews = previews;
        this.execution = execution;
        this.requests = requests;
        this.safetyStates = safetyStates;
        this.audit = audit;
        this.preflight = preflight;
        this.liveExecutionProperties = liveExecutionProperties;
        this.verifications = verifications;
        this.instruments = instruments;
    }

    public AutomatedStatus status() {
        TradingProfile profile = profiles.current();
        return new AutomatedStatus(
                properties.isEnabled(),
                liveExecutionEnabled(),
                profile.mode().name(),
                kiteProperties.isMarketDataEnabled(),
                kiteProperties.isOrderRoutingEnabled(),
                auth.hasCurrentAccessToken(),
                safety.state().killSwitchEnabled(),
                properties.getMaxSignalAgeSeconds(),
                properties.orderQuantityCap(),
                properties.getOrderType(),
                currentSafetyState().uncertainForTradingDate(OffsetDateTime.now()));
    }

    private boolean liveExecutionEnabled() {
        return liveExecutionProperties.isEnabled();
    }

    public AutomatedStatus recoverAfterReconciliation() {
        if (safety.state().killSwitchEnabled())
            throw new IllegalStateException(
                    "Disable the kill switch only after broker status has been reviewed");
        execution.reconcileTrackedOrders();
        if (requests.existsByOrderIdIsNullAndStatus("UNKNOWN")) {
            throw new IllegalStateException(
                    "Unconfirmed Kite submissions remain; automation stays blocked");
        }
        if (requests.countByStatusIn(OPEN_STATUSES) > 0) {
            throw new IllegalStateException(
                    "Open or partially filled orders remain; automation stays blocked");
        }
        AutomationSafetyStateEntity state = currentSafetyState();
        state.clear();
        safetyStates.save(state);
        audit.record(
                "AUTOMATION_RECOVERED",
                "AUTOMATION_SAFETY",
                "GLOBAL",
                "Broker state reconciled and automation unblocked");
        return status();
    }

    public void onConfirmedRetest(
            String provider,
            long instrumentToken,
            String symbol,
            SignalEngine.Candle candle,
            SignalEngine.TradeSignal signal,
            CandleInterval interval) {
        if (signal == null || signal.type() == SignalEngine.SignalType.NO_TRADE) return;

        String normalizedSymbol = symbol == null ? "" : symbol.trim().toUpperCase();
        String signalKey =
                "AUTO-"
                        + provider
                        + "-"
                        + normalizedSymbol
                        + "-"
                        + candle.timestamp()
                        + "-"
                        + signal.type();
        String analysis = describeSignal(signal);
        boolean submissionUncertain = false;
        safeRecord(
                provider,
                instrumentToken,
                normalizedSymbol,
                candle,
                signal,
                "RECEIVED",
                analysis,
                null);
        try {
            if (currentSafetyState().uncertainForTradingDate(OffsetDateTime.now()))
                throw new IllegalStateException(
                        "Previous broker result is uncertain; manual reconciliation is required");

            LiveExecutionPreflightService.Preflight preflightResult = preflight.run();
            analysis += "\n\nExecution preflight:\n" + describePreflight(preflightResult);
            if (!preflightResult.ready()) {
                throw new IllegalStateException(
                        "Live execution preflight failed: "
                                + preflightResult.checks().stream()
                                        .filter(check -> !check.passed())
                                        .map(LiveExecutionPreflightService.Check::detail)
                                        .reduce((a, b) -> a + "; " + b)
                                        .orElse("unknown"));
            }
            if (!properties.isEnabled()) {
                throw new IllegalStateException(
                        "Automated execution is disabled; signal recorded for review only");
            }

            TradingProfile profile = profiles.current();
            OffsetDateTime now = OffsetDateTime.now(INDIA);
            require(profile, sessions, now, kiteProperties, auth, safety, candle, interval);
            OrderSide side =
                    signal.type() == SignalEngine.SignalType.WATCH_LONG
                            ? OrderSide.BUY
                            : OrderSide.SELL;
            BigDecimal entry = signal.referencePrice();
            BigDecimal stop = signal.invalidationReference();
            if (entry == null || stop == null || entry.signum() <= 0 || stop.signum() <= 0) {
                throw new IllegalStateException(
                        "Signal has no positive entry and invalidation prices");
            }
            if ((side == OrderSide.BUY && stop.compareTo(entry) >= 0)
                    || (side == OrderSide.SELL && stop.compareTo(entry) <= 0)) {
                throw new IllegalStateException(
                        "Signal invalidation must be below entry for BUY and above entry for SELL");
            }
            MarketInstrumentEntity instrument =
                    instruments
                            .findByProviderAndInstrumentToken(provider, instrumentToken)
                            .orElseThrow(
                                    () ->
                                            new IllegalStateException(
                                                    "Signal instrument is no longer present in the"
                                                            + " synced NSE instrument list"));
            entry =
                    alignToTick(
                            entry,
                            instrument.getTickSize(),
                            side == OrderSide.BUY ? RoundingMode.DOWN : RoundingMode.UP);
            stop =
                    alignToTick(
                            stop,
                            instrument.getTickSize(),
                            side == OrderSide.BUY ? RoundingMode.DOWN : RoundingMode.UP);
            analysis +=
                    "\n\nOrder prices after exchange rounding\n"
                            + "Entry %s · Stop %s · Tick size %s"
                                    .formatted(
                                            entry.toPlainString(),
                                            stop.toPlainString(),
                                            decimal(instrument.getTickSize()));
            if ((side == OrderSide.BUY && stop.compareTo(entry) >= 0)
                    || (side == OrderSide.SELL && stop.compareTo(entry) <= 0)) {
                throw new IllegalStateException(
                        "Signal entry and invalidation collapse to the same exchange tick");
            }
            OrderPreview preview =
                    previews.previewLive(
                            new ExecutionPreviewService.OrderRequest(
                                    normalizedSymbol, side, entry, stop, 1));
            analysis +=
                    "\n\nRisk preview: allowed="
                            + preview.allowed()
                            + ", maxQuantity="
                            + preview.maxAllowedQuantity()
                            + ", proposedRisk="
                            + preview.proposedRisk()
                            + ", reasons="
                            + String.join(" · ", preview.reasons());
            if (!preview.allowed() || preview.maxAllowedQuantity() <= 0) {
                throw new IllegalStateException(
                        "Signal failed risk validation: " + String.join("; ", preview.reasons()));
            }
            long quantity = properties.sizeOrder(preview.maxAllowedQuantity());
            if (quantity <= 0)
                throw new IllegalStateException("Calculated automated quantity is zero");
            analysis += "\n\nAutomated sizing · "
                    + properties.getQuantityMode().name()
                    + " · Selected quantity " + quantity;

            BigDecimal plannedDistance = entry.subtract(stop).abs();
            BigDecimal reward = plannedDistance.multiply(properties.getTargetRiskReward());
            BigDecimal plannedTarget = alignToTick(
                    side == OrderSide.BUY ? entry.add(reward) : entry.subtract(reward),
                    instrument.getTickSize(),
                    side == OrderSide.BUY ? RoundingMode.DOWN : RoundingMode.UP);
            analysis += "\n\nPlanned stop distance "
                    + plannedDistance.toPlainString()
                    + " INR per share · Estimated target "
                    + plannedTarget.toPlainString();
            if (plannedTarget.signum() <= 0)
                throw new IllegalStateException("Calculated target must be positive");
            var economicsBlock =
                    IntradayTradeEconomics.entryBlock(entry, stop, plannedTarget, side, quantity);
            if (economicsBlock.isPresent()) throw new IllegalStateException(economicsBlock.get());

            String orderType = properties.getOrderType();
            Integer expiryMinutes =
                    "LIMIT".equals(orderType)
                            ? Math.toIntExact(
                                    AutomatedExecutionProperties.ENTRY_LIFETIME.toMinutes())
                            : null;
            BrokerOrderRequest request =
                    new BrokerOrderRequest(
                            normalizedSymbol,
                            side,
                            quantity,
                            orderType,
                            entry,
                            null,
                            profile.product(),
                            profile.exchange(),
                            expiryMinutes == null ? "DAY" : "TTL",
                            stop,
                            expiryMinutes);
            if (expiryMinutes != null)
                analysis += "\n\nEntry validity: " + expiryMinutes + " minutes at Kite.";
            analysis += "\n\nFinal live risk verification runs inside order admission.";
            BrokerOrderResponse response = execution.place(signalKey, request);
            if (response.status() == BrokerOrderStatus.REJECTED) {
                safeRecord(
                        provider,
                        instrumentToken,
                        normalizedSymbol,
                        candle,
                        signal,
                        "ORDER_REJECTED",
                        analysis
                                + "\n\nDecision: ORDER_REJECTED\nReason: "
                                + safe(response.message()),
                        null);
                return;
            }
            if (response.orderId() == null) {
                submissionUncertain = response.status() == BrokerOrderStatus.UNKNOWN;
                throw new IllegalStateException(response.message());
            }
            safeRecord(
                    provider,
                    instrumentToken,
                    normalizedSymbol,
                    candle,
                    signal,
                    "ORDER_SUBMITTED",
                    analysis + "\n\nDecision: broker entry submitted.",
                    response.orderId());
            audit.record(
                    "AUTOMATED_ORDER_SUBMITTED",
                    "AUTOMATION_SIGNAL",
                    signalKey,
                    "symbol="
                            + normalizedSymbol
                            + ", signal="
                            + signal.type()
                            + ", token="
                            + instrumentToken
                            + ", candle="
                            + candle.timestamp()
                            + ", quantity="
                            + quantity);
        } catch (RuntimeException error) {
            String eventType =
                    submissionUncertain ? "AUTOMATED_ORDER_UNCERTAIN" : "AUTOMATED_ORDER_SKIPPED";
            String decision = submissionUncertain ? "ORDER_UNCERTAIN" : "BLOCKED";
            String reason = safe(error.getMessage());
            if (error instanceof KiteOrderExecutionProvider.ReadRateLimitedException) {
                reason = "Blocked before submission — " + reason;
            }
            String finalAnalysis = analysis + "\n\nDecision: " + decision + "\nReason: " + reason;
            safeRecord(
                    provider,
                    instrumentToken,
                    normalizedSymbol,
                    candle,
                    signal,
                    decision,
                    finalAnalysis,
                    null);
            if (submissionUncertain) {
                AutomationSafetyStateEntity state = currentSafetyState();
                state.markUncertain(safe(error.getMessage()));
                safetyStates.save(state);
            }
            audit.record(
                    eventType,
                    "AUTOMATION_SIGNAL",
                    signalKey,
                    "symbol="
                            + normalizedSymbol
                            + ", signal="
                            + signal.type()
                            + ", reason="
                            + safe(error.getMessage()));
        }
    }

    private void safeRecord(
            String provider,
            long instrumentToken,
            String symbol,
            SignalEngine.Candle candle,
            SignalEngine.TradeSignal signal,
            String decision,
            String analysis,
            String orderId) {
        try {
            verifications.record(
                    provider, instrumentToken, symbol, candle, signal, decision, analysis, orderId);
        } catch (RuntimeException error) {
            audit.record(
                    "SIGNAL_VERIFICATION_RECORD_FAILED",
                    "SIGNAL_VERIFICATION",
                    symbol + "-" + candle.timestamp(),
                    safe(error.getMessage()));
        }
    }

    private String describeSignal(SignalEngine.TradeSignal signal) {
        return "Signal: "
                + signal.type().name()
                + "\nReference: "
                + decimal(signal.referencePrice())
                + " · VWAP: "
                + decimal(signal.vwap())
                + "\nInvalidation: "
                + decimal(signal.invalidationReference())
                + " · Opening range: "
                + decimal(signal.openingRangeLow())
                + " – "
                + decimal(signal.openingRangeHigh())
                + "\nVolume baseline: "
                + decimal(signal.averageVolume())
                + " · Required threshold: "
                + decimal(signal.volumeThreshold())
                + "\nRationale: "
                + String.join(" · ", signal.reasons());
    }

    private String describePreflight(LiveExecutionPreflightService.Preflight result) {
        return result.checks().stream()
                .map(
                        check ->
                                (check.passed() ? "PASS " : "BLOCK ")
                                        + check.name()
                                        + ": "
                                        + check.detail())
                .collect(Collectors.joining("\n"));
    }

    private String decimal(BigDecimal value) {
        return value == null ? "—" : value.stripTrailingZeros().toPlainString();
    }

    private void require(
            TradingProfile profile,
            MarketSessionService sessions,
            OffsetDateTime now,
            KiteConnectProperties kiteProperties,
            KiteAuthService auth,
            SafetyService safety,
            SignalEngine.Candle candle,
            CandleInterval interval) {
        if (profile.mode() != TradingMode.LIVE)
            throw new IllegalStateException("Trading profile is not LIVE");
        if (!kiteProperties.isOrderRoutingEnabled())
            throw new IllegalStateException("Kite order routing is disabled");
        if (!auth.hasCurrentAccessToken())
            throw new IllegalStateException("Kite session is not connected");
        if (safety.state().killSwitchEnabled())
            throw new IllegalStateException("Kill switch is enabled");
        if (!sessions.isNewEntryAllowed(now))
            throw new IllegalStateException(
                    "New entries are closed outside the configured 09:30-14:45 window");
        OffsetDateTime candleEnd = candle.timestamp().plus(interval.candleDuration());
        if (candleEnd.isAfter(now)) throw new IllegalStateException("Candle is not complete");
        if (Duration.between(candleEnd, now).getSeconds() > properties.getMaxSignalAgeSeconds()) {
            throw new IllegalStateException("Signal is stale");
        }
    }

    private String safe(String message) {
        return message == null || message.isBlank() ? "unknown safety rejection" : message;
    }

    private BigDecimal alignToTick(
            BigDecimal value, BigDecimal tickSize, RoundingMode roundingMode) {
        if (tickSize == null || tickSize.signum() <= 0) return value;
        return value.divide(tickSize, 0, roundingMode).multiply(tickSize).stripTrailingZeros();
    }

    private AutomationSafetyStateEntity currentSafetyState() {
        return safetyStates
                .findById(1)
                .orElseGet(() -> safetyStates.save(AutomationSafetyStateEntity.initial()));
    }

    public record AutomatedStatus(
            boolean enabled,
            boolean liveExecutionEnabled,
            String profileMode,
            boolean marketDataEnabled,
            boolean routingEnabled,
            boolean sessionConnected,
            boolean killSwitchEnabled,
            int maxSignalAgeSeconds,
            Long maxOrderQuantity,
            String orderType,
            boolean uncertainBrokerState) {}
}
