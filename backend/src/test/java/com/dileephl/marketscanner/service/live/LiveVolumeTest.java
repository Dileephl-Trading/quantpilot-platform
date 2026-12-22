package com.dileephl.marketscanner.service.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.config.ScannerProperties;
import com.dileephl.marketscanner.dto.LiveFeedStatus;
import com.dileephl.marketscanner.entity.LiveCandleEntity;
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
import com.dileephl.marketscanner.service.execution.AutomatedExecutionService;
import com.dileephl.marketscanner.service.strategy.StrategyPaperService;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

class LiveVolumeTest {
    @Test
    void recordsPartialCoverageSeparatelyAndKeepsEqualVolumeDeltas() {
        var india = ZoneOffset.ofHoursMinutes(5, 30);
        var first = LocalDate.now(india).atTime(10, 0).atOffset(india);
        var price = new BigDecimal("924.10");
        var feed = mock(LiveMarketDataFeed.class);
        var data = mock(MarketDataProvider.class);
        var watchlist = mock(WatchlistEntryRepository.class);
        var candles = mock(LiveCandleRepository.class);
        var session = mock(MarketSessionService.class);
        var scanner = new ScannerProperties();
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
                        candles,
                        session,
                        new SignalEngine(scanner),
                        scanner,
                        mock(AutomatedExecutionService.class),
                        mock(SignalVerificationService.class),
                        new KiteConnectProperties(),
                        mock(StrategyPaperService.class),
                        mock(ManualSetupService.class));

        try {
            live.start();
            ArgumentCaptor<Consumer<LiveMarketTick>> consumer = ArgumentCaptor.captor();
            verify(feed).start(eq(Set.of(42L)), consumer.capture());
            var callback = consumer.getValue();
            callback.accept(
                    new LiveMarketTick(42, first.plusSeconds(1), price, 0, true, null, null));
            callback.accept(tick(first.plusSeconds(2), price, 20));
            callback.accept(tick(first.plusSeconds(3), price, 0));
            var next = first.plusMinutes(5);
            callback.accept(tick(next, price, 12));
            callback.accept(tick(next, price, 12));
            callback.accept(tick(next.plusMinutes(5), price, 20));

            var saved = ArgumentCaptor.forClass(LiveCandleEntity.class);
            verify(candles, times(2)).save(saved.capture());
            var rows = saved.getAllValues();
            assertThat(rows.getFirst().getEvaluationType()).isEqualTo("INCOMPLETE_DATA");
            assertThat(rows.getFirst().getVolume()).isEqualTo(20);
            assertThat(rows.getLast().getVolume()).isEqualTo(24);
            verify(data, timeout(1000))
                    .historicalCandles(42, CandleInterval.FIVE_MINUTE, first, next);
        } finally {
            live.shutdownExecutionExecutor();
        }
    }

    private LiveMarketTick tick(OffsetDateTime at, BigDecimal price, long quantity) {
        return new LiveMarketTick(42, at, price, quantity);
    }
}
