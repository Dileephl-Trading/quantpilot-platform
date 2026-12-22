package com.dileephl.marketscanner.controller;

import com.dileephl.marketscanner.dto.LiveCandleView;
import com.dileephl.marketscanner.dto.LiveFeedStatus;
import com.dileephl.marketscanner.dto.LiveSignalView;
import com.dileephl.marketscanner.dto.LiveWatchlistView;
import com.dileephl.marketscanner.dto.PagedResponse;
import com.dileephl.marketscanner.dto.SignalVerificationView;
import com.dileephl.marketscanner.dto.WatchAlertView;
import com.dileephl.marketscanner.service.live.LiveMarketAutomationSupervisor;
import com.dileephl.marketscanner.service.live.LiveMarketService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/** Manages live monitoring, watchlists and scanner history. */
@RestController
@RequestMapping("/api/v1/live-market")
public class LiveMarketController {

    private final LiveMarketService liveMarketService;
    private final LiveMarketAutomationSupervisor supervisor;

    public LiveMarketController(
            LiveMarketService liveMarketService, LiveMarketAutomationSupervisor supervisor) {
        this.liveMarketService = liveMarketService;
        this.supervisor = supervisor;
    }

    @PostMapping("/watchlist")
    public ResponseEntity<LiveWatchlistView> addToWatchlist(
            @Valid @RequestBody AddWatchlistRequest request) {
        return ResponseEntity.ok(liveMarketService.addToWatchlist(request.instrumentToken()));
    }

    @GetMapping("/watchlist")
    public ResponseEntity<List<LiveWatchlistView>> watchlist() {
        return ResponseEntity.ok(liveMarketService.watchlist());
    }

    @DeleteMapping("/watchlist/{instrumentToken}")
    public ResponseEntity<Void> removeFromWatchlist(@PathVariable long instrumentToken) {
        liveMarketService.removeFromWatchlist(instrumentToken);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/watchlist/defaults")
    public ResponseEntity<List<LiveWatchlistView>> defaultWatchlist() {
        return ResponseEntity.ok(liveMarketService.defaultWatchlist());
    }

    @PostMapping("/watchlist/defaults")
    public ResponseEntity<LiveWatchlistView> saveDefaultSymbol(
            @Valid @RequestBody AddWatchlistRequest request) {
        return ResponseEntity.ok(liveMarketService.saveDefaultSymbol(request.instrumentToken()));
    }

    @DeleteMapping("/watchlist/defaults/{instrumentToken}")
    public ResponseEntity<Void> removeDefaultSymbol(@PathVariable long instrumentToken) {
        liveMarketService.removeDefaultSymbol(instrumentToken);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/start")
    public ResponseEntity<LiveFeedStatus> start() {
        liveMarketService.prepareDefaultWatchlist();
        return ResponseEntity.ok(liveMarketService.start());
    }

    @PostMapping("/stop")
    public ResponseEntity<LiveFeedStatus> stop() {
        return ResponseEntity.ok(liveMarketService.stop());
    }

    @GetMapping("/status")
    public ResponseEntity<LiveFeedStatus> status() {
        return ResponseEntity.ok(liveMarketService.status());
    }

    @GetMapping("/startup-status")
    public LiveMarketAutomationSupervisor.StartupStatus startupStatus() {
        return supervisor.startupStatus();
    }

    @GetMapping("/signals")
    public ResponseEntity<List<LiveSignalView>> signals(
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "25") int limit) {
        return ResponseEntity.ok(liveMarketService.recentSignals(symbol, type, limit));
    }

    @GetMapping("/watch-alerts")
    public ResponseEntity<List<WatchAlertView>> watchAlerts() {
        return ResponseEntity.ok(liveMarketService.recentWatchAlerts());
    }

    @GetMapping("/manual-setups")
    public ResponseEntity<List<WatchAlertView>> manualSetups() {
        return ResponseEntity.ok(liveMarketService.recentManualSetups());
    }

    @GetMapping("/signals/page")
    public ResponseEntity<PagedResponse<LiveSignalView>> signalPage(
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int pageSize) {
        return ResponseEntity.ok(
                liveMarketService.currentSignalsPage(symbol, type, page, pageSize));
    }

    @GetMapping("/candles")
    public ResponseEntity<List<LiveCandleView>> candles() {
        return ResponseEntity.ok(liveMarketService.recentCandles());
    }

    @GetMapping("/candles/page")
    public ResponseEntity<PagedResponse<LiveCandleView>> candlePage(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate date,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int pageSize,
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                    OffsetDateTime candleStart) {
        return ResponseEntity.ok(
                liveMarketService.candlesPage(page, pageSize, symbol, candleStart, date));
    }

    @GetMapping("/verifications/page")
    public ResponseEntity<PagedResponse<SignalVerificationView>> verificationPage(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate date,
            @RequestParam(defaultValue = "7") int days,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int pageSize) {
        return ResponseEntity.ok(liveMarketService.verificationPage(days, page, pageSize, date));
    }

    @GetMapping("/history")
    public ResponseEntity<Map<String, Object>> history(@RequestParam(defaultValue = "7") int days) {
        return ResponseEntity.ok(
                Map.of(
                        "days", Math.clamp(days, 1, 7),
                        "watchSetups", liveMarketService.historyCandles(days)));
    }

    @GetMapping("/history/page")
    public ResponseEntity<LiveMarketService.MonitorHistoryPage> historyPage(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate date,
            @RequestParam(defaultValue = "7") int days,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int pageSize) {
        return ResponseEntity.ok(liveMarketService.historyPage(days, page, pageSize, date));
    }

    public record AddWatchlistRequest(@Positive long instrumentToken) {}
}
