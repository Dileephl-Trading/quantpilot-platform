package com.dileephl.marketscanner.service.execution;

import com.dileephl.marketscanner.dto.BrokerOrderResponse;
import com.dileephl.marketscanner.entity.ExecutionOrderEventEntity;
import com.dileephl.marketscanner.entity.ExecutionRequestEntity;
import com.dileephl.marketscanner.model.BrokerOrderStatus;
import com.dileephl.marketscanner.repository.ExecutionOrderEventRepository;
import com.dileephl.marketscanner.repository.ExecutionRequestRepository;
import com.dileephl.marketscanner.service.audit.AuditTrailService;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;

@Service
public class BrokerSubmissionStore {

    private final AuditTrailService audit;
    private final ExecutionRequestRepository requests;
    private final ExecutionOrderEventRepository events;

    public BrokerSubmissionStore(
            ExecutionRequestRepository requests,
            ExecutionOrderEventRepository events,
            AuditTrailService audit) {
        this.audit = audit;
        this.requests = requests;
        this.events = events;
    }

    // Commit the tracking row before sending the request to Kite.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reserve(ExecutionRequestEntity request) {
        requests.saveAndFlush(request);
        audit.record(
                "BROKER_ORDER_SUBMISSION_RESERVED",
                "EXECUTION_REQUEST",
                request.brokerTag(),
                "symbol=" + request.symbol() + ", role=" + request.exitRole());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<ExecutionRequestEntity> pending() {
        return requests.findByOrderIdIsNullAndStatus(BrokerOrderStatus.UNKNOWN.name());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean reportOverdue(String tag) {
        ExecutionRequestEntity request = requests.lockByBrokerTag(tag).orElseThrow();
        if (!request.markSubmissionOverdue(OffsetDateTime.now())) return false;
        audit.record(
                "BROKER_ORDER_SUBMISSION_OVERDUE",
                "EXECUTION_REQUEST",
                tag,
                "Verify "
                        + request.symbol()
                        + " orders and net position in Kite before submitting again.");
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public BrokerOrderResponse confirm(String tag, BrokerOrderResponse response) {
        ExecutionRequestEntity request = requests.lockByBrokerTag(tag).orElseThrow();
        if (request.awaitingBrokerOrder()) {
            request.confirmSubmission(response);
            if (response.orderId() != null) {
                events.save(ExecutionOrderEventEntity.from(response));
            }
        }
        return request.response();
    }
}
