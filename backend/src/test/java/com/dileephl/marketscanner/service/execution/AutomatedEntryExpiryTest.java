package com.dileephl.marketscanner.service.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dileephl.marketscanner.config.AutomatedExecutionProperties;
import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.config.LiveExecutionProperties;
import com.dileephl.marketscanner.dto.BrokerOrderRequest;
import com.dileephl.marketscanner.dto.BrokerOrderResponse;
import com.dileephl.marketscanner.dto.OrderPreview;
import com.dileephl.marketscanner.entity.AutomationSafetyStateEntity;
import com.dileephl.marketscanner.entity.MarketInstrumentEntity;
import com.dileephl.marketscanner.model.BrokerOrderStatus;
import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.model.TradingMode;
import com.dileephl.marketscanner.model.TradingProfile;
import com.dileephl.marketscanner.repository.AutomationSafetyStateRepository;
import com.dileephl.marketscanner.repository.ExecutionRequestRepository;
import com.dileephl.marketscanner.repository.MarketInstrumentRepository;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.SignalEngine.SignalType;
import com.dileephl.marketscanner.service.SignalEngine.TradeSignal;
import com.dileephl.marketscanner.service.TradingProfileService;
import com.dileephl.marketscanner.service.audit.AuditTrailService;
import com.dileephl.marketscanner.service.live.SignalVerificationService;
import com.dileephl.marketscanner.service.zerodha.KiteAuthService;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

class AutomatedEntryExpiryTest {

    @Test
    void confirmedRetestSubmitsAnEntryWithTwoMinutesValidity() {
        var now = OffsetDateTime.now();
        var price = new BigDecimal("2505.20");
        var stop = new BigDecimal("2497");
        var automation = new AutomatedExecutionProperties();
        automation.setEnabled(true);
        var kite = new KiteConnectProperties();
        kite.setOrderRoutingEnabled(true);
        var auth = mock(KiteAuthService.class);
        when(auth.hasCurrentAccessToken()).thenReturn(true);
        var sessions = mock(MarketSessionService.class);
        when(sessions.isNewEntryAllowed(any())).thenReturn(true);
        var profiles = mock(TradingProfileService.class);
        var profile = mock(TradingProfile.class);
        when(profile.mode()).thenReturn(TradingMode.LIVE);
        when(profile.exchange()).thenReturn("NSE");
        when(profile.product()).thenReturn("MIS");
        when(profiles.current()).thenReturn(profile);
        var preflight = mock(LiveExecutionPreflightService.class);
        when(preflight.run())
                .thenReturn(new LiveExecutionPreflightService.Preflight(true, List.of()));
        var safetyStates = mock(AutomationSafetyStateRepository.class);
        when(safetyStates.findById(1))
                .thenReturn(Optional.of(AutomationSafetyStateEntity.initial()));
        var instruments = mock(MarketInstrumentRepository.class);
        when(instruments.findByProviderAndInstrumentToken("KITE", 42))
                .thenReturn(
                        Optional.of(
                                new MarketInstrumentEntity(
                                        "KITE",
                                        42,
                                        "NSE",
                                        "NSE",
                                        "MPHASIS",
                                        "MPHASIS",
                                        "EQ",
                                        new BigDecimal("0.05"),
                                        1,
                                        now)));
        var previews = mock(ExecutionPreviewService.class);
        when(previews.previewLive(any()))
                .thenReturn(new OrderPreview(true, 1, price.subtract(stop), List.of(), "LIVE"));
        var execution = mock(BrokerOrderExecutionService.class);
        when(execution.place(anyString(), any()))
                .thenReturn(
                        new BrokerOrderResponse(
                                "entry",
                                "MPHASIS",
                                OrderSide.BUY,
                                1,
                                0,
                                null,
                                BrokerOrderStatus.PENDING,
                                "",
                                now));
        var safety = mock(SafetyService.class);
        when(safety.state()).thenReturn(new SafetyService.SafetyState(false, ""));
        var service =
                new AutomatedExecutionService(
                        automation,
                        profiles,
                        sessions,
                        kite,
                        auth,
                        safety,
                        previews,
                        execution,
                        mock(ExecutionRequestRepository.class),
                        safetyStates,
                        mock(AuditTrailService.class),
                        preflight,
                        new LiveExecutionProperties(),
                        mock(SignalVerificationService.class),
                        instruments);
        var candle = new Candle(now.minusMinutes(5), price, price, stop, price, 300);
        var signal =
                new TradeSignal(
                        "MPHASIS",
                        SignalType.WATCH_LONG,
                        price,
                        stop,
                        stop,
                        new BigDecimal("2450"),
                        new BigDecimal("100"),
                        new BigDecimal("150"),
                        stop,
                        List.of("Confirmed retest"));

        service.onConfirmedRetest(
                "KITE", 42, "MPHASIS", candle, signal, CandleInterval.FIVE_MINUTE);

        var order = ArgumentCaptor.forClass(BrokerOrderRequest.class);
        verify(execution).place(anyString(), order.capture());
        assertEquals("TTL", order.getValue().validity());
        assertEquals(2, order.getValue().validityTtlMinutes());
    }
}
