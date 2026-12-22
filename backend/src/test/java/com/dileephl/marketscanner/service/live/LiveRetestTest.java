package com.dileephl.marketscanner.service.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.config.ScannerProperties;
import com.dileephl.marketscanner.dto.LiveFeedStatus;
import com.dileephl.marketscanner.entity.WatchlistEntryEntity;
import com.dileephl.marketscanner.integration.marketdata.LiveMarketDataFeed;
import com.dileephl.marketscanner.integration.marketdata.MarketDataProvider;
import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.model.LiveMarketTick;
import com.dileephl.marketscanner.repository.LiveCandleRepository;
import com.dileephl.marketscanner.repository.LiveSignalRepository;
import com.dileephl.marketscanner.repository.MarketInstrumentRepository;
import com.dileephl.marketscanner.repository.WatchlistEntryRepository;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.SignalEngine;
import com.dileephl.marketscanner.service.SignalEngine.SignalType;
import com.dileephl.marketscanner.service.SignalEngine.TradeSignal;
import com.dileephl.marketscanner.service.execution.AutomatedExecutionService;
import com.dileephl.marketscanner.service.strategy.StrategyPaperService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

class LiveRetestTest {
    @ParameterizedTest
    @CsvSource({"true,true", "false,true", "true,false", "false,false"})
    void sendsOnlyAConfirmedRetestThatStillHoldsAtTheNextTick(
            boolean longSetup, boolean levelStillHolds) {
        var open = sessionOpen();
        var monitor = monitor();
        var execution = monitor.execution();
        var verification = monitor.verification();
        try {
            var ticks = monitor.start();
            sendOpeningRange(ticks, open, longSetup);
            var breakout = open.plusMinutes(25);
            var retest = open.plusMinutes(30);
            sendBar(ticks, breakout, longSetup, "100.10", "101.20", "99.80", "101.10", 300);
            sendBar(ticks, retest, longSetup, "101.10", "101.20", "100.10", "100.90", 100);
            verifyDecision(verification, breakout, "WAITING_FOR_RETEST", "Breakout level 100");
            verifyNoInteractions(execution);

            var repeated = open.plusMinutes(35);
            sendBar(
                    ticks,
                    repeated,
                    longSetup,
                    levelStillHolds ? "101" : "99.9",
                    "101.20",
                    "100.10",
                    "100.90",
                    650);
            if (!levelStillHolds) {
                verifyDecision(
                        verification,
                        retest,
                        "BLOCKED",
                        longSetup ? "live price 99.9, stop 100" : "live price 100.1, stop 100");
                verifyNoInteractions(execution);
                return;
            }
            var signal = ArgumentCaptor.forClass(TradeSignal.class);
            verify(execution, timeout(1500))
                    .onConfirmedRetest(
                            eq("KITE"),
                            eq(42L),
                            eq("SBIN"),
                            argThat(candle -> candle.timestamp().isEqual(retest)),
                            signal.capture(),
                            eq(CandleInterval.FIVE_MINUTE));
            assertThat(signal.getValue().type())
                    .isEqualTo(longSetup ? SignalType.WATCH_LONG : SignalType.WATCH_SHORT);
            assertThat(signal.getValue().referencePrice())
                    .isEqualByComparingTo(longSetup ? "100.90" : "99.10");
            assertThat(signal.getValue().invalidationReference()).isEqualByComparingTo("100");
            verify(monitor.suggestions())
                    .onConfirmedRetest(
                            eq("SBIN"),
                            any(),
                            argThat(setup -> setup.confirmed() && setup.level().intValue() == 100),
                            argThat(candle -> candle.timestamp().isEqual(retest)));

            ticks.accept(tick(open.plusMinutes(40), longSetup, "100.90", 10));
            verifyDecision(
                    verification,
                    repeated,
                    "RETEST_ALREADY_CONFIRMED",
                    "This breakout already had one confirmed retest");
            verify(execution).onConfirmedRetest(any(), anyLong(), any(), any(), any(), any());
        } finally {
            monitor.live().shutdownExecutionExecutor();
        }
    }

    @Test
    void explainsAContinuationAndAnInvalidatedRetestWithoutSubmitting() {
        var open = sessionOpen();
        var monitor = monitor();
        try {
            var ticks = monitor.start();
            sendOpeningRange(ticks, open, true);
            sendBar(ticks, open.plusMinutes(25), true, "100", "101.2", "99.8", "101.1", 100);
            var continuation = open.plusMinutes(30);
            sendBar(ticks, continuation, true, "101.1", "101.6", "101.05", "101.50", 300);
            sendBar(ticks, open.plusMinutes(35), true, "101.5", "101.5", "99.5", "99.7", 100);
            verifyDecision(
                    monitor.verification(),
                    continuation,
                    "NO_FRESH_BREAKOUT",
                    "Reason: The previous candle closed outside the opening range (101.1 vs"
                            + " 99–100)");
            verifyDecision(
                    monitor.verification(),
                    continuation,
                    "NO_FRESH_BREAKOUT",
                    "Candle volume 300 · Baseline 100.00 · Required volume 150.0000");

            var breakout = open.plusMinutes(40);
            sendBar(ticks, breakout, true, "99.7", "101.25", "99.6", "101.10", 600);
            var failure = open.plusMinutes(45);
            sendBar(ticks, failure, true, "101.1", "101.1", "99.55", "99.75", 100);
            ticks.accept(tick(open.plusMinutes(50), true, "99.7", 10));
            verifyDecision(
                    monitor.verification(), breakout, "WAITING_FOR_RETEST", "Breakout level 100");
            verifyDecision(
                    monitor.verification(),
                    failure,
                    "RETEST_INVALIDATED",
                    "Close 99.75 had to stay above 100");
            verifyNoInteractions(monitor.execution());
        } finally {
            monitor.live().shutdownExecutionExecutor();
        }
    }

    @Test
    void explainsThePriceCheckThatPreventedRetestConfirmationAtExpiry() {
        var open = sessionOpen();
        var monitor = monitor();
        try {
            var ticks = monitor.start();
            sendOpeningRange(ticks, open, true);
            sendBar(ticks, open.plusMinutes(25), true, "100", "101.2", "99.8", "101.1", 300);
            for (int minute : List.of(30, 35, 40)) {
                sendBar(
                        ticks,
                        open.plusMinutes(minute),
                        true,
                        "101.1",
                        "101.8",
                        "101",
                        "101.7",
                        100);
            }
            ticks.accept(tick(open.plusMinutes(45), true, "101.7", 1));
            verifyDecision(
                    monitor.verification(),
                    open.plusMinutes(40),
                    "RETEST_EXPIRED",
                    "Candle low 101 missed breakout level 100 by 1. Maximum distance");
            verifyNoInteractions(monitor.execution());
        } finally {
            monitor.live().shutdownExecutionExecutor();
        }
    }

    private Monitor monitor() {
        var feed = mock(LiveMarketDataFeed.class);
        var data = mock(MarketDataProvider.class);
        var watchlist = mock(WatchlistEntryRepository.class);
        var session = mock(MarketSessionService.class);
        var execution = mock(AutomatedExecutionService.class);
        var verification = mock(SignalVerificationService.class);
        var scanner = new ScannerProperties();
        scanner.setOpeningRangeCandles(2);
        scanner.setVolumeLookback(2);
        scanner.setMinimumCandles(5);
        when(feed.providerName()).thenReturn("KITE");
        when(feed.status())
                .thenReturn(
                        new LiveFeedStatus("KITE", "STOPPED", 0, 20, null, null, Map.of(), null));
        when(watchlist.findByProviderAndEnabledTrueOrderBySymbolAsc("KITE"))
                .thenReturn(List.of(new WatchlistEntryEntity("KITE", 42, "SBIN")));
        when(data.historicalCandles(anyLong(), any(), any(), any())).thenReturn(List.of());
        when(session.isOpenNow()).thenReturn(true);
        when(session.isOpen(any())).thenReturn(true);
        when(session.isNewEntryAllowed(any())).thenReturn(true);
        var suggestions = mock(ManualSetupService.class);

        var live =
                new LiveMarketService(
                        feed,
                        data,
                        mock(MarketInstrumentRepository.class),
                        watchlist,
                        mock(LiveSignalRepository.class),
                        mock(LiveCandleRepository.class),
                        session,
                        new SignalEngine(scanner),
                        scanner,
                        execution,
                        verification,
                        new KiteConnectProperties(),
                        mock(StrategyPaperService.class),
                        suggestions);
        return new Monitor(live, feed, execution, verification, suggestions);
    }

    private OffsetDateTime sessionOpen() {
        var india = ZoneOffset.ofHoursMinutes(5, 30);
        return LocalDate.now(india).atTime(9, 15).atOffset(india);
    }

    private void sendOpeningRange(
            Consumer<LiveMarketTick> ticks, OffsetDateTime open, boolean longSetup) {
        for (int slot = 0; slot < 5; slot++) {
            sendBar(
                    ticks,
                    open.plusMinutes(5L * slot),
                    longSetup,
                    "99.40",
                    "100",
                    "99",
                    "99.50",
                    100);
        }
    }

    private void verifyDecision(
            SignalVerificationService verification,
            OffsetDateTime at,
            String decision,
            String explanation) {
        verify(verification, timeout(1500))
                .record(
                        eq("KITE"),
                        eq(42L),
                        eq("SBIN"),
                        argThat(candle -> candle.timestamp().isEqual(at)),
                        any(),
                        eq(decision),
                        contains(explanation),
                        isNull());
    }

    private void sendBar(
            Consumer<LiveMarketTick> ticks,
            OffsetDateTime start,
            boolean longSetup,
            String open,
            String high,
            String low,
            String close,
            long volume) {
        ticks.accept(tick(start, longSetup, open, 1));
        ticks.accept(tick(start.plusSeconds(1), longSetup, high, 1));
        ticks.accept(tick(start.plusSeconds(2), longSetup, low, 1));
        ticks.accept(tick(start.plusSeconds(3), longSetup, close, volume - 3));
    }

    private LiveMarketTick tick(OffsetDateTime at, boolean longSetup, String price, long volume) {
        BigDecimal value = new BigDecimal(price);
        return new LiveMarketTick(
                42, at, longSetup ? value : BigDecimal.valueOf(200).subtract(value), volume);
    }

    private record Monitor(
            LiveMarketService live,
            LiveMarketDataFeed feed,
            AutomatedExecutionService execution,
            SignalVerificationService verification,
            ManualSetupService suggestions) {
        private Consumer<LiveMarketTick> start() {
            live.start();
            ArgumentCaptor<Consumer<LiveMarketTick>> subscription = ArgumentCaptor.captor();
            verify(feed).start(eq(Set.of(42L)), subscription.capture());
            return subscription.getValue();
        }
    }
}
