package com.dileephl.marketscanner.service.execution;

import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.dto.BrokerPosition;
import com.dileephl.marketscanner.model.TradingMode;
import com.dileephl.marketscanner.model.TradingProfile;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.TradingProfileService;
import com.dileephl.marketscanner.service.audit.AuditTrailService;
import com.dileephl.marketscanner.service.zerodha.KiteAuthService;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

/** Runs pending-order cancellation and square-off at the session cutoffs. */
@Service
public class SessionCloseoutService {

    private final MarketSessionService sessions;
    private final TradingProfileService profiles;
    private final KiteConnectProperties kite;
    private final KiteAuthService auth;
    private final BrokerOrderExecutionService execution;
    private final SafetyService safety;
    private final AuditTrailService audit;
    private LocalDate lastCancelDate;
    private LocalDate lastSquareOffDate;
    private LocalDate lastDeadlineDate;

    public SessionCloseoutService(
            MarketSessionService sessions,
            TradingProfileService profiles,
            KiteConnectProperties kite,
            KiteAuthService auth,
            BrokerOrderExecutionService execution,
            SafetyService safety,
            AuditTrailService audit) {
        this.sessions = sessions;
        this.profiles = profiles;
        this.kite = kite;
        this.auth = auth;
        this.execution = execution;
        this.safety = safety;
        this.audit = audit;
    }

    @Scheduled(fixedDelayString = "${scanner.execution.status-poll-ms:5000}")
    public synchronized void supervise() {
        TradingProfile profile = profiles.current();
        if (profile.mode() != TradingMode.LIVE
                || !kite.isOrderRoutingEnabled()
                || !auth.hasCurrentAccessToken()) return;
        OffsetDateTime now = OffsetDateTime.now(ZoneId.of("Asia/Kolkata"));
        LocalDate date = now.toLocalDate();
        if (sessions.isCancelPendingDue(now) && !date.equals(lastCancelDate)) {
            try {
                execution.cancelTrackedOpenOrders();
                lastCancelDate = date;
                audit.record(
                        "SESSION_PENDING_ENTRIES_CANCELLED",
                        "TRADING_SAFETY",
                        "GLOBAL",
                        "cutoff=14:55");
            } catch (RuntimeException error) {
                audit.record(
                        "SESSION_PENDING_CANCEL_FAILED",
                        "TRADING_SAFETY",
                        "GLOBAL",
                        error.getMessage());
            }
        }
        if (sessions.isSquareOffDue(now) && !date.equals(lastSquareOffDate)) {
            try {
                execution.squareOffPositionsForSafety();
                // A successful request closes this phase for the day.
                lastSquareOffDate = date;
            } catch (RuntimeException error) {
                audit.record(
                        "SESSION_SQUARE_OFF_RETRY", "TRADING_SAFETY", "GLOBAL", error.getMessage());
            }
        }
        if (sessions.isHardFlatDeadline(now) && !date.equals(lastDeadlineDate)) {
            try {
                List<BrokerPosition> remaining =
                        execution.currentPositions().stream()
                                .filter(BrokerPosition::open)
                                .filter(
                                        position ->
                                                profile.product() == null
                                                        || profile.product().isBlank()
                                                        || profile.product()
                                                                .equalsIgnoreCase(
                                                                        position.product()))
                                .toList();
                if (!remaining.isEmpty()) {
                    execution.squareOffPositionsForSafety();
                    audit.record(
                            "SESSION_HARD_FLAT_RETRY_SUBMITTED",
                            "TRADING_SAFETY",
                            "GLOBAL",
                            "remainingPositions=" + remaining.size());
                }
            } catch (RuntimeException error) {
                audit.record(
                        "SESSION_HARD_FLAT_RETRY_FAILED",
                        "TRADING_SAFETY",
                        "GLOBAL",
                        error.getMessage());
            } finally {
                lastDeadlineDate = date;
            }
            safety.enable(
                    "Hard flat deadline reached; live automation remains blocked until positions are reviewed");
            audit.record(
                    "SESSION_HARD_FLAT_DEADLINE_REACHED",
                    "TRADING_SAFETY",
                    "GLOBAL",
                    "deadline=15:03");
        }
    }
}
