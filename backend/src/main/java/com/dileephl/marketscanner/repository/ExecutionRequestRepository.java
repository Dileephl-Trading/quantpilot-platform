package com.dileephl.marketscanner.repository;

import com.dileephl.marketscanner.entity.ExecutionRequestEntity;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExecutionRequestRepository extends JpaRepository<ExecutionRequestEntity, UUID> {

    Page<ExecutionRequestEntity>
            findByProtectiveFalseAndCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtDescIdAsc(
                    OffsetDateTime start, OffsetDateTime end, Pageable page);

    @Query(
            """
            select sum(request.realisedPnl) from ExecutionRequestEntity request
            where request.protective = false
              and request.createdAt >= :start and request.createdAt < :end
            """)
    BigDecimal sumRealisedPnlForEntries(
            @Param("start") OffsetDateTime start, @Param("end") OffsetDateTime end);

    Optional<ExecutionRequestEntity> findByIdempotencyKey(String idempotencyKey);

    List<ExecutionRequestEntity> findByOrderIdIsNullAndStatus(String status);

    boolean existsByOrderIdIsNullAndStatus(String status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select request from ExecutionRequestEntity request where request.brokerTag = :tag")
    Optional<ExecutionRequestEntity> lockByBrokerTag(@Param("tag") String tag);

    boolean existsBySymbolAndSideAndStatusIn(
            String symbol, String side, Collection<String> statuses);

    boolean existsBySymbolAndProtectionIncidentIsNotNull(String symbol);

    boolean existsBySymbolAndStatusIn(String symbol, Collection<String> statuses);

    List<ExecutionRequestEntity> findByStatusIn(Collection<String> statuses);

    List<ExecutionRequestEntity> findByProtectiveFalseAndStatusIn(Collection<String> statuses);

    long countByStatusIn(Collection<String> statuses);

    long countBySymbolAndProtectiveTrueAndCreatedAtGreaterThanEqual(
            String symbol, OffsetDateTime createdAt);

    Optional<ExecutionRequestEntity> findTopBySymbolOrderByCreatedAtDesc(String symbol);

    Optional<ExecutionRequestEntity> findTopBySymbolAndProtectiveFalseOrderByCreatedAtDesc(
            String symbol);

    Optional<ExecutionRequestEntity> findByOrderId(String orderId);

    Optional<ExecutionRequestEntity> findByParentOrderIdAndProtectiveTrue(String parentOrderId);

    Optional<ExecutionRequestEntity> findByParentOrderIdAndExitRole(
            String parentOrderId, String exitRole);

    List<ExecutionRequestEntity> findByCreatedAtGreaterThanEqualOrderByCreatedAtDesc(
            OffsetDateTime createdAt);

    Page<ExecutionRequestEntity> findByCreatedAtGreaterThanEqualOrderByCreatedAtDesc(
            OffsetDateTime createdAt, Pageable pageable);

    Page<ExecutionRequestEntity>
            findByProtectiveFalseAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(
                    OffsetDateTime createdAt, Pageable pageable);
}
