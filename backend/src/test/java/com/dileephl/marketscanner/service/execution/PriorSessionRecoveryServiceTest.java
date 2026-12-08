package com.dileephl.marketscanner.service.execution;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.dileephl.marketscanner.dto.BrokerPosition;
import com.dileephl.marketscanner.entity.AutomationSafetyStateEntity;
import com.dileephl.marketscanner.integration.zerodha.KiteOrderExecutionProvider;
import com.dileephl.marketscanner.repository.AutomationSafetyStateRepository;
import com.dileephl.marketscanner.repository.ExecutionRequestRepository;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.audit.AuditTrailService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

class PriorSessionRecoveryServiceTest {

    private final MarketSessionService sessions = mock(MarketSessionService.class);
    private final AutomationSafetyStateRepository states =
            mock(AutomationSafetyStateRepository.class);
    private final ExecutionRequestRepository requests = mock(ExecutionRequestRepository.class);
    private final KiteOrderExecutionProvider broker = mock(KiteOrderExecutionProvider.class);
    private final AuditTrailService audit = mock(AuditTrailService.class);
    private final AutomationSafetyStateEntity state = mock(AutomationSafetyStateEntity.class);
    private final PriorSessionRecoveryService service =
            new PriorSessionRecoveryService(sessions, states, requests, broker, audit);
    private final OffsetDateTime now = OffsetDateTime.now(ZoneId.of("Asia/Kolkata"));

    @BeforeEach
    void priorIncident() {
        when(states.findById(1)).thenReturn(Optional.of(state));
        when(state.uncertainBrokerState()).thenReturn(true);
        when(state.updatedAt()).thenReturn(now.minusDays(1));
        when(sessions.isOpenNow()).thenReturn(true);
    }

    @Test
    void clearsAnOlderIncidentWhenBrokerAndLocalOrdersAreClear() {
        when(states.clearReviewedIncident(eq(now.minusDays(1)), any())).thenReturn(1);
        service.review();
        verify(audit)
                .record(
                        eq("AUTOMATION_PRIOR_SESSION_RECOVERED"),
                        eq("AUTOMATION_SAFETY"),
                        eq("GLOBAL"),
                        anyString());
    }

    @Test
    void keepsAnIncidentFromTheCurrentTradingDate() {
        when(state.updatedAt()).thenReturn(now);
        service.review();
        verifyNoInteractions(broker, audit);
        verify(states, never()).clearReviewedIncident(any(), any());
    }

    @Test
    void keepsTheFlagIfAnyTrackedOrderRemainsUnresolved() {
        when(requests.countByStatusIn(any())).thenReturn(1L);
        service.review();
        verifyNoInteractions(broker, audit);
        verify(states, never()).clearReviewedIncident(any(), any());
    }

    @Test
    void keepsTheFlagWhenAWorkingBrokerOrderExists() {
        when(broker.hasWorkingOrders()).thenReturn(true);
        service.review();
        verify(states, never()).clearReviewedIncident(any(), any());
        verifyNoInteractions(audit);
    }

    @Test
    void keepsTheFlagIfThereIsOpenExposureOrTheBrokerReadFails() {
        when(broker.positions())
                .thenReturn(List.of(new BrokerPosition("SBIN", "NSE", "MIS", 1, null)))
                .thenThrow(new IllegalStateException("broker unavailable"));
        service.review();
        assertThrows(IllegalStateException.class, service::review);
        verify(states, never()).clearReviewedIncident(any(), any());
        verifyNoInteractions(audit);
    }
}
