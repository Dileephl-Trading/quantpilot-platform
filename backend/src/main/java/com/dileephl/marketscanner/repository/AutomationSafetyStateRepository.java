package com.dileephl.marketscanner.repository;

import com.dileephl.marketscanner.entity.AutomationSafetyStateEntity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;

public interface AutomationSafetyStateRepository
        extends JpaRepository<AutomationSafetyStateEntity, Integer> {

    @Modifying
    @Query(
            """
            update AutomationSafetyStateEntity state
            set state.uncertainBrokerState = false, state.reason = '', state.updatedAt = :now
            where state.id = 1 and state.uncertainBrokerState = true
              and state.updatedAt = :expectedUpdatedAt
            """)
    int clearReviewedIncident(
            @Param("expectedUpdatedAt") OffsetDateTime expectedUpdatedAt,
            @Param("now") OffsetDateTime now);
}
