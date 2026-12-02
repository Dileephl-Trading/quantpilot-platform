package com.dileephl.marketscanner.repository;

import com.dileephl.marketscanner.entity.ExecutionOrderEventEntity;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ExecutionOrderEventRepository
        extends JpaRepository<ExecutionOrderEventEntity, UUID> {

    List<ExecutionOrderEventEntity> findByOrderIdOrderByObservedAtDesc(String orderId);
}
