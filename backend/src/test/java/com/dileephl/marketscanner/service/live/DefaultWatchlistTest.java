package com.dileephl.marketscanner.service.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.config.ScannerProperties;
import com.dileephl.marketscanner.dto.LiveWatchlistView;
import com.dileephl.marketscanner.entity.MarketInstrumentEntity;
import com.dileephl.marketscanner.entity.WatchlistEntryEntity;
import com.dileephl.marketscanner.integration.marketdata.LiveMarketDataFeed;
import com.dileephl.marketscanner.integration.marketdata.MarketDataProvider;
import com.dileephl.marketscanner.repository.LiveCandleRepository;
import com.dileephl.marketscanner.repository.LiveSignalRepository;
import com.dileephl.marketscanner.repository.MarketInstrumentRepository;
import com.dileephl.marketscanner.repository.WatchlistEntryRepository;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.SignalEngine;
import com.dileephl.marketscanner.service.execution.AutomatedExecutionService;
import com.dileephl.marketscanner.service.strategy.StrategyPaperService;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

class DefaultWatchlistTest {
    private final MarketSessionService session = mock(MarketSessionService.class);
    private final Map<Long, WatchlistEntryEntity> entries = new HashMap<>();
    private final KiteConnectProperties kite = new KiteConnectProperties();
    private final LiveMarketService service = service();

    @Test
    void restoresOnlyUserSavedDefaultsAtTheNextSession() {
        assertThat(service.defaultWatchlist()).isEmpty();
        assertThat(service.prepareDefaultWatchlist()).isEmpty();

        assertThat(service.saveDefaultSymbol(1L).enabled()).isFalse();
        assertThat(service.defaultWatchlist())
                .extracting(LiveWatchlistView::symbol)
                .containsExactly("INFY");
        assertThat(service.watchlist()).isEmpty();
        assertThatThrownBy(() -> service.addToWatchlist(2L))
                .isInstanceOf(IllegalStateException.class);

        when(session.isOpenNow()).thenReturn(true);
        assertThat(service.prepareDefaultWatchlist())
                .extracting(LiveWatchlistView::symbol)
                .containsExactly("INFY");
        assertThat(service.addToWatchlist(2L).autoManaged()).isFalse();
        assertThat(service.watchlist())
                .extracting(LiveWatchlistView::symbol)
                .containsExactly("INFY", "SBIN");
        assertThatThrownBy(() -> service.removeFromWatchlist(1L))
                .isInstanceOf(IllegalArgumentException.class);

        service.endSession();
        assertThat(service.prepareDefaultWatchlist())
                .extracting(LiveWatchlistView::symbol)
                .containsExactly("INFY");

        service.removeDefaultSymbol(1L);
        assertThat(service.prepareDefaultWatchlist()).isEmpty();
        assertThat(service.defaultWatchlist()).isEmpty();
    }

    @Test
    void preservesActiveSessionEntriesWhenARequestedDefaultHasNoAvailableSlot() {
        kite.setMaxLiveInstruments(1);
        when(session.isOpenNow()).thenReturn(true);
        service.addToWatchlist(2L);
        assertThat(service.saveDefaultSymbol(1L).enabled()).isFalse();
        assertThat(service.watchlist())
                .extracting(LiveWatchlistView::symbol)
                .containsExactly("SBIN");
        assertThatThrownBy(() -> service.saveDefaultSymbol(2L))
                .isInstanceOf(IllegalStateException.class);

        service.removeFromWatchlist(2L);
        assertThat(service.watchlist())
                .extracting(LiveWatchlistView::symbol)
                .containsExactly("INFY");
    }

    private LiveMarketService service() {
        var feed = mock(LiveMarketDataFeed.class);
        when(feed.providerName()).thenReturn("KITE");
        var instruments = mock(MarketInstrumentRepository.class);
        when(instruments.findByProviderAndInstrumentToken("KITE", 1L))
                .thenReturn(Optional.of(instrument(1L, "INFY")));
        when(instruments.findByProviderAndInstrumentToken("KITE", 2L))
                .thenReturn(Optional.of(instrument(2L, "SBIN")));
        var watchlist = mock(WatchlistEntryRepository.class);
        when(watchlist.findByProviderAndInstrumentToken(eq("KITE"), anyLong()))
                .thenAnswer(call -> Optional.ofNullable(entries.get(call.<Long>getArgument(1))));
        when(watchlist.findByProviderAndEnabledTrueOrderBySymbolAsc("KITE"))
                .thenAnswer(
                        call ->
                                entries.values().stream()
                                        .filter(WatchlistEntryEntity::isEnabled)
                                        .sorted(
                                                Comparator.comparing(
                                                        WatchlistEntryEntity::getSymbol))
                                        .toList());
        when(watchlist.findByProviderAndAutoManagedTrueOrderBySymbolAsc("KITE"))
                .thenAnswer(
                        call ->
                                entries.values().stream()
                                        .filter(WatchlistEntryEntity::isAutoManaged)
                                        .sorted(
                                                Comparator.comparing(
                                                        WatchlistEntryEntity::getSymbol))
                                        .toList());
        when(watchlist.save(any(WatchlistEntryEntity.class)))
                .thenAnswer(
                        call -> {
                            WatchlistEntryEntity entry = call.getArgument(0);
                            entries.put(entry.getInstrumentToken(), entry);
                            return entry;
                        });
        var scanner = new ScannerProperties();
        return new LiveMarketService(
                feed,
                mock(MarketDataProvider.class),
                instruments,
                watchlist,
                mock(LiveSignalRepository.class),
                mock(LiveCandleRepository.class),
                session,
                new SignalEngine(scanner),
                scanner,
                mock(AutomatedExecutionService.class),
                mock(SignalVerificationService.class),
                kite,
                mock(StrategyPaperService.class),
                mock(ManualSetupService.class));
    }

    private MarketInstrumentEntity instrument(long token, String symbol) {
        return new MarketInstrumentEntity(
                "KITE",
                token,
                "NSE",
                "NSE",
                symbol,
                symbol,
                "EQ",
                new BigDecimal("0.05"),
                1,
                OffsetDateTime.now());
    }
}
