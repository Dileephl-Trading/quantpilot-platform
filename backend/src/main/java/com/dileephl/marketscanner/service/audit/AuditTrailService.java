package com.dileephl.marketscanner.service.audit;

import com.dileephl.marketscanner.dto.AuditEventView;
import com.dileephl.marketscanner.dto.PagedResponse;
import com.dileephl.marketscanner.entity.AuditEventEntity;
import com.dileephl.marketscanner.repository.AuditEventRepository;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Service
public class AuditTrailService {

    private static final ZoneOffset INDIA_OFFSET = ZoneOffset.ofHoursMinutes(5, 30);
    private static final int MAX_PAGE_SIZE = 50;

    private final AuditEventRepository events;

    public AuditTrailService(AuditEventRepository events) {
        this.events = events;
    }

    @Transactional
    public void record(String eventType, String aggregateType, String aggregateId, String details) {
        events.save(AuditEventEntity.of(eventType, aggregateType, aggregateId, details));
    }

    @Transactional(readOnly = true)
    public boolean hasRecentEvent(
            String eventType, String aggregateType, String aggregateId, OffsetDateTime cutoff) {
        return events.existsByEventTypeAndAggregateTypeAndAggregateIdAndOccurredAtAfter(
                eventType, aggregateType, aggregateId, cutoff);
    }

    @Transactional(readOnly = true)
    public List<AuditEventView> recent(int limit) {
        int safeLimit = Math.clamp(limit, 1, 200);
        return events.findByOccurredAtGreaterThanEqualOrderByOccurredAtDesc(
                        OffsetDateTime.now(INDIA_OFFSET).minusDays(7), PageRequest.of(0, safeLimit))
                .map(AuditEventEntity::view)
                .getContent();
    }

    @Transactional(readOnly = true)
    public PagedResponse<AuditEventView> recentPage(int page, int pageSize) {
        int safePage = Math.max(0, page);
        int safePageSize = Math.clamp(pageSize, 1, MAX_PAGE_SIZE);
        return PagedResponse.from(
                events.findByOccurredAtGreaterThanEqualOrderByOccurredAtDesc(
                        OffsetDateTime.now(INDIA_OFFSET).minusDays(7),
                        PageRequest.of(safePage, safePageSize)),
                AuditEventEntity::view);
    }
}
