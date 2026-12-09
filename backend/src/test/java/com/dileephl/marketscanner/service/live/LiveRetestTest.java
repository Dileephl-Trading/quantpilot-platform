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
        var india = ZoneOffset.ofHoursMinutes(5, 30);
        var open = LocalDate.now(india).atTime(9, 15).atOffset(india);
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
                        mock(StrategyPaperService.class));
        try {
            live.start();
            ArgumentCaptor<Consumer<LiveMarketTick>> subscription = ArgumentCaptor.captor();
            verify(feed).start(eq(Set.of(42L)), subscription.capture());
            var ticks = subscription.getValue();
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
            var breakout = open.plusMinutes(25);
            var retest = open.plusMinutes(30);
            sendBar(ticks, breakout, longSetup, "100.10", "101.20", "99.80", "101.10", 300);
            sendBar(ticks, retest, longSetup, "101.10", "101.20", "100.10", "100.90", 100);
            verify(verification, timeout(1500))
                    .record(
                            eq("KITE"),
                            eq(42L),
                            eq("SBIN"),
                            argThat(candle -> candle.timestamp().isEqual(breakout)),
                            any(),
                            eq("WAITING_FOR_RETEST"),
                            any(),
                            isNull());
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
                verify(verification, timeout(1500))
                        .record(
                                eq("KITE"),
                                eq(42L),
                                eq("SBIN"),
                                argThat(candle -> candle.timestamp().isEqual(retest)),
                                any(),
                                eq("BLOCKED"),
                                contains("Live price had reached the stop level"),
                                isNull());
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

            ticks.accept(tick(open.plusMinutes(40), longSetup, "100.90", 10));
            verify(verification, timeout(1500))
                    .record(
                            eq("KITE"),
                            eq(42L),
                            eq("SBIN"),
                            argThat(candle -> candle.timestamp().isEqual(repeated)),
                            any(),
                            eq("BLOCKED"),
                            any(),
                            isNull());
            verify(execution).onConfirmedRetest(any(), anyLong(), any(), any(), any(), any());
        } finally {
            live.shutdownExecutionExecutor();
        }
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
}
