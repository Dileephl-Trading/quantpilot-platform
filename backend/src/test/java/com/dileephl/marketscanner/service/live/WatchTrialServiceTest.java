package com.dileephl.marketscanner.service.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dileephl.marketscanner.config.AutomatedExecutionProperties;
import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.config.LiveExecutionProperties;
import com.dileephl.marketscanner.config.MarketSessionProperties;
import com.dileephl.marketscanner.integration.marketdata.MarketDataProvider;
import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.TradingProfileService;
import com.dileephl.marketscanner.service.live.ManualPullbackRules.Setup;
import com.dileephl.marketscanner.service.live.ManualPullbackRules.Strategy;
import com.dileephl.marketscanner.service.live.SuggestionOutcome.Status;
import com.dileephl.marketscanner.service.live.WatchTrialStore.Row;
import com.dileephl.marketscanner.service.live.WatchTrialStore.Trial;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

class WatchTrialServiceTest {
    private final WatchTrialStore store = mock(WatchTrialStore.class);
    private final MarketDataProvider prices = mock(MarketDataProvider.class);
    private final MarketSessionProperties hours = new MarketSessionProperties();

    @Test
    void beginsOnTheNextSessionWhenTheMarketHasClosedAndLastsTenSessions() {
        when(store.trial()).thenReturn(Optional.empty(),
                Optional.of(new Trial(LocalDate.parse("2026-12-28"), LocalDate.parse("2027-01-08"), null, null, null)));
        service("2026-12-25T18:00:00+05:30").update();
        verify(store).begin(LocalDate.parse("2026-12-28"), LocalDate.parse("2027-01-08"));
    }

    @Test
    void savesAResultAndKeepsScoringOtherSuggestionsWhenOnePriceFails() {
        when(prices.providerName()).thenReturn("KITE");
        when(store.trial()).thenReturn(Optional.of(new Trial(LocalDate.parse("2026-12-22"),
                LocalDate.parse("2027-01-04"), null, null, null)));
        when(store.unsettled(eq("KITE"), any(), any())).thenReturn(List.of(row(1), row(2)));
        when(prices.historicalCandles(eq(1L), any(), any(), any())).thenThrow(new IllegalStateException("no session"));
        var start = OffsetDateTime.parse("2026-12-22T10:22:00+05:30");
        when(prices.historicalCandles(eq(2L), eq(CandleInterval.MINUTE), any(), any())).thenReturn(List.of(
                candle(start, "100", "104"), candle(start.plusMinutes(1), "104", "105")));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service("2026-12-22T11:00:00+05:30").update())
                .hasMessage("no session");
        verify(store).save(argThat(row -> row.token() == 2), argThat(result -> result.status() == Status.TARGET), any());
        verify(store, org.mockito.Mockito.never()).save(argThat(row -> row.token() == 1), any(), any());
    }

    @Test
    void suggestionAndScoringClassesDoNotReferToOrderRouting() throws IOException {
        for (Class<?> type : List.of(WatchTrialService.class, WatchTrialStore.class, ManualSetupService.class,
                SuggestionOutcome.class, OpeningVolumeLeaders.class, ManualPullbackRules.class)) {
            try (var bytes = type.getResourceAsStream(type.getSimpleName() + ".class")) {
                assertThat(new String(bytes.readAllBytes(), StandardCharsets.ISO_8859_1)).as(type.getSimpleName())
                        .doesNotContain("service/execution", "integration/execution", "BrokerOrder",
                                "OrderExecutionProvider");
            }
        }
    }

    private WatchTrialService service(String now) {
        var clock = Clock.fixed(OffsetDateTime.parse(now).toInstant(), ZoneId.of("Asia/Kolkata"));
        return new WatchTrialService(store, prices, new MarketSessionService(hours), hours,
                mock(TradingProfileService.class), new KiteConnectProperties(), new LiveExecutionProperties(),
                new AutomatedExecutionProperties(), clock);
    }

    private static Row row(long token) {
        var at = OffsetDateTime.parse("2026-12-22T10:20:07+05:30");
        return new Row("KITE", token, "SBIN", at, new Setup(Strategy.OPENING_VOLUME_BREAKOUT, OrderSide.BUY, at,
                new BigDecimal("99"), new BigDecimal("101"), new BigDecimal("98"), new BigDecimal("104")), null, null);
    }

    private static Candle candle(OffsetDateTime at, String open, String close) {
        return new Candle(at, new BigDecimal(open), new BigDecimal(close), new BigDecimal(open), new BigDecimal(close), 10);
    }
}
