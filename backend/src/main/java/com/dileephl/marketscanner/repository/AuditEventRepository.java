package com.dileephl.marketscanner.repository;

import com.dileephl.marketscanner.entity.AuditEventEntity;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public interface AuditEventRepository extends JpaRepository<AuditEventEntity, UUID> {
    List<AuditEventEntity> findTop200ByOrderByOccurredAtDesc();

    boolean existsByEventTypeAndAggregateTypeAndAggregateIdAndOccurredAtAfter(
            String eventType, String aggregateType, String aggregateId, OffsetDateTime cutoff);

    Page<AuditEventEntity> findByOccurredAtGreaterThanEqualOrderByOccurredAtDesc(
            OffsetDateTime cutoff, Pageable pageable);
}
