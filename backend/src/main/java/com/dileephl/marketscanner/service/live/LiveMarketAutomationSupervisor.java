package com.dileephl.marketscanner.service.live;

import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.dto.InstrumentSyncResult;
import com.dileephl.marketscanner.dto.LiveFeedStatus;
import com.dileephl.marketscanner.dto.LiveWatchlistView;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.audit.AuditTrailService;
import com.dileephl.marketscanner.service.marketdata.MarketInstrumentService;
import com.dileephl.marketscanner.service.zerodha.KiteAuthService;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

/** Manages the market monitor independently of browser sessions. */
@Service
public class LiveMarketAutomationSupervisor {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private final LiveMarketService liveMarket;
    private final KiteConnectProperties kite;
    private final KiteAuthService auth;
    private final MarketSessionService sessions;
    private final AuditTrailService audit;
    private final MarketInstrumentService instruments;
    private String lastFailure;
    private LocalDate lastStartedDate;
    private volatile LocalDate defaultsPreparedDate;
    private volatile LocalDate instrumentsSyncedDate;
    private volatile String blockedStep;
    private LocalDate watchlistClearedDate;

    public LiveMarketAutomationSupervisor(
            LiveMarketService liveMarket,
            KiteConnectProperties kite,
            KiteAuthService auth,
            MarketSessionService sessions,
            AuditTrailService audit,
            MarketInstrumentService instruments) {
        this.liveMarket = liveMarket;
        this.kite = kite;
        this.auth = auth;
        this.sessions = sessions;
        this.audit = audit;
        this.instruments = instruments;
    }

    @Scheduled(
            fixedDelayString = "${scanner.zerodha.automation-supervisor-ms:15000}",
            initialDelayString = "${scanner.zerodha.automation-supervisor-initial-delay-ms:5000}")
    public synchronized void supervise() {
        if (!kite.isMarketDataEnabled()) return;

        LiveFeedStatus status = liveMarket.status();
        if (!sessions.isOpenNow()) {
            blockedStep = null;
            int disabled = liveMarket.endSession();
            if (!today().equals(watchlistClearedDate)) {
                watchlistClearedDate = today();
                defaultsPreparedDate = null;
            }
            if (!"STOPPED".equalsIgnoreCase(status.state())) {
                audit.record(
                        "LIVE_MONITOR_STOPPED_SESSION_BOUNDARY",
                        "LIVE_MONITOR",
                        "GLOBAL",
                        sessions.status().reason());
            }
            if (disabled > 0) {
                audit.record(
                        "LIVE_WATCHLIST_CLEARED_SESSION_BOUNDARY",
                        "LIVE_MONITOR",
                        "GLOBAL",
                        "Expired "
                                + disabled
                                + " active watchlist symbols at the session boundary; defaults will"
                                + " be prepared next session");
            }
            return;
        }
        if (!auth.hasCurrentAccessToken()) {
            blockedStep = null;
            if (!"STOPPED".equalsIgnoreCase(status.state())) {
                liveMarket.stopForSessionBoundary();
                audit.record(
                        "LIVE_MONITOR_STOPPED_KITE_SESSION",
                        "LIVE_MONITOR",
                        "GLOBAL",
                        "Daily Kite session is missing, expired, or invalid");
            }
            return;
        }
        if (!today().equals(instrumentsSyncedDate)) {
            try {
                InstrumentSyncResult synced = instruments.syncNseCashEquities();
                instrumentsSyncedDate = today();
                blockedStep = null;
                lastFailure = null;
                audit.record(
                        "LIVE_NSE_SYMBOLS_AUTO_SYNCED",
                        "LIVE_MONITOR",
                        "GLOBAL",
                        "Synced "
                                + synced.savedInstruments()
                                + " NSE cash instruments for the current Kite session");
            } catch (RuntimeException error) {
                blockedStep = "sync";
                String reason =
                        error.getMessage() == null
                                ? "unknown NSE instrument sync failure"
                                : error.getMessage();
                if (!reason.equals(lastFailure)) {
                    lastFailure = reason;
                    audit.record(
                            "LIVE_NSE_SYMBOLS_AUTO_SYNC_BLOCKED", "LIVE_MONITOR", "GLOBAL", reason);
                }
                return;
            }
        }
        if (!today().equals(defaultsPreparedDate)) {
            try {
                List<LiveWatchlistView> prepared = liveMarket.prepareDefaultWatchlist();
                defaultsPreparedDate = today();
                blockedStep = null;
                watchlistClearedDate = null;
                audit.record(
                        "LIVE_DEFAULT_WATCHLIST_PREPARED",
                        "LIVE_MONITOR",
                        "GLOBAL",
                        "Prepared the session watchlist with "
                                + prepared.size()
                                + " enabled symbols");
            } catch (RuntimeException error) {
                blockedStep = "watchlist";
                String reason =
                        error.getMessage() == null
                                ? "unknown default watchlist failure"
                                : error.getMessage();
                if (!reason.equals(lastFailure)) {
                    lastFailure = reason;
                    audit.record(
                            "LIVE_DEFAULT_WATCHLIST_BLOCKED", "LIVE_MONITOR", "GLOBAL", reason);
                }
                return;
            }
        }
        if (!liveMarket.watchlist().isEmpty() && "STOPPED".equalsIgnoreCase(status.state())) {
            try {
                LiveFeedStatus started = liveMarket.startAutomatically();
                blockedStep = null;
                if (!"STOPPED".equalsIgnoreCase(started.state())
                        && !today().equals(lastStartedDate)) {
                    lastStartedDate = today();
                    lastFailure = null;
                    audit.record(
                            "LIVE_MONITOR_AUTO_STARTED",
                            "LIVE_MONITOR",
                            "GLOBAL",
                            "Started from the server scheduler after a valid Kite session was"
                                + " available");
                }
            } catch (RuntimeException error) {
                blockedStep = "monitor";
                String reason =
                        error.getMessage() == null
                                ? "unknown monitor start failure"
                                : error.getMessage();
                if (!reason.equals(lastFailure)) {
                    lastFailure = reason;
                    audit.record(
                            "LIVE_MONITOR_AUTO_START_BLOCKED", "LIVE_MONITOR", "GLOBAL", reason);
                }
            }
        }
    }

    public StartupStatus startupStatus() {
        LocalDate date = today();
        var session = sessions.status();
        return new StartupStatus(
                kite.isMarketDataEnabled(),
                auth.hasCurrentAccessToken(),
                date.equals(instrumentsSyncedDate),
                date.equals(defaultsPreparedDate),
                session.open(),
                session.reason(),
                liveMarket.isManuallyStoppedToday(),
                blockedStep);
    }

    public record StartupStatus(
            boolean enabled,
            boolean kiteConnected,
            boolean instrumentsSynced,
            boolean watchlistPrepared,
            boolean marketOpen,
            String sessionReason,
            boolean manuallyStopped,
            String blockedStep) {}

    private LocalDate today() {
        return ZonedDateTime.now(INDIA).toLocalDate();
    }
}
