package com.dileephl.marketscanner.service.execution;

import com.dileephl.marketscanner.dto.BrokerPosition;
import com.dileephl.marketscanner.entity.AutomationSafetyStateEntity;
import com.dileephl.marketscanner.integration.zerodha.KiteOrderExecutionProvider;
import com.dileephl.marketscanner.repository.AutomationSafetyStateRepository;
import com.dileephl.marketscanner.repository.ExecutionRequestRepository;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.audit.AuditTrailService;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

@Service
public class PriorSessionRecoveryService {

    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final List<String> UNRESOLVED =
            List.of("PENDING", "OPEN", "PARTIALLY_FILLED", "UNKNOWN");

    private final MarketSessionService sessions;
    private final AutomationSafetyStateRepository safetyStates;
    private final ExecutionRequestRepository requests;
    private final KiteOrderExecutionProvider broker;
    private final AuditTrailService audit;

    public PriorSessionRecoveryService(
            MarketSessionService sessions,
            AutomationSafetyStateRepository safetyStates,
            ExecutionRequestRepository requests,
            KiteOrderExecutionProvider broker,
            AuditTrailService audit) {
        this.sessions = sessions;
        this.safetyStates = safetyStates;
        this.requests = requests;
        this.broker = broker;
        this.audit = audit;
    }

    @Transactional
    public void review() {
        AutomationSafetyStateEntity state = safetyStates.findById(1).orElse(null);
        if (state == null || !state.uncertainBrokerState()) return;

        OffsetDateTime now = OffsetDateTime.now(INDIA);
        if (!state.updatedAt().atZoneSameInstant(INDIA).toLocalDate().isBefore(now.toLocalDate())
                || !sessions.isOpenNow()
                || requests.countByStatusIn(UNRESOLVED) > 0
                || broker.hasWorkingOrders()
                || broker.positions().stream().anyMatch(BrokerPosition::open)) return;

        // A decision made against an older snapshot must not clear a concurrent incident.
        if (safetyStates.clearReviewedIncident(state.updatedAt(), now) == 1) {
            audit.record(
                    "AUTOMATION_PRIOR_SESSION_RECOVERED",
                    "AUTOMATION_SAFETY",
                    "GLOBAL",
                    "No unresolved local orders, working Kite orders or open Kite positions. "
                            + "Previous incident at "
                            + state.updatedAt().atZoneSameInstant(INDIA)
                            + ": "
                            + state.reason());
        }
    }
}
