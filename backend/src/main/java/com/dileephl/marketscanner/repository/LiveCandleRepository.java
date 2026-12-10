package com.dileephl.marketscanner.repository;

import com.dileephl.marketscanner.entity.LiveCandleEntity;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface LiveCandleRepository extends JpaRepository<LiveCandleEntity, UUID> {
    Page<LiveCandleEntity>
            findByCandleStartGreaterThanEqualAndCandleStartLessThanOrderByCandleStartDesc(
                    OffsetDateTime start, OffsetDateTime end, Pageable page);

    Page<LiveCandleEntity>
            findByCandleStartGreaterThanEqualAndCandleStartLessThanAndEvaluationTypeInOrderByCandleStartDescIdAsc(
                    OffsetDateTime start,
                    OffsetDateTime end,
                    Collection<String> evaluationTypes,
                    Pageable page);

    boolean existsByProviderAndInstrumentTokenAndCandleStart(
            String provider, long instrumentToken, OffsetDateTime candleStart);

    List<LiveCandleEntity>
            findByProviderAndInstrumentTokenAndCandleStartGreaterThanEqualAndCandleStartLessThanOrderByCandleStartAsc(
                    String provider,
                    long instrumentToken,
                    OffsetDateTime start,
                    OffsetDateTime end);

    List<LiveCandleEntity> findTop100ByOrderByCandleStartDesc();

    List<LiveCandleEntity> findByGeneratedAtAfterOrderByGeneratedAtDesc(OffsetDateTime cutoff);

    Page<LiveCandleEntity> findByGeneratedAtGreaterThanEqualOrderByGeneratedAtDesc(
            OffsetDateTime cutoff, Pageable pageable);

    Page<LiveCandleEntity> findBySymbolAndCandleStartOrderByGeneratedAtDesc(
            String symbol, OffsetDateTime candleStart, Pageable pageable);

    List<LiveCandleEntity> findByGeneratedAtAfterAndEvaluationTypeInOrderByGeneratedAtDesc(
            OffsetDateTime cutoff, Collection<String> evaluationTypes);

    Page<LiveCandleEntity>
            findByGeneratedAtGreaterThanEqualAndEvaluationTypeInOrderByGeneratedAtDesc(
                    OffsetDateTime cutoff, Collection<String> evaluationTypes, Pageable pageable);
}
