package com.dileephl.marketscanner.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.time.ZoneId;

@Entity
@Table(name = "automation_safety_state")
public class AutomationSafetyStateEntity {

    @Id private Integer id;

    @Column(nullable = false)
    private boolean uncertainBrokerState;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String reason;

    @Column(nullable = false)
    private OffsetDateTime updatedAt;

    protected AutomationSafetyStateEntity() {}

    public static AutomationSafetyStateEntity initial() {
        AutomationSafetyStateEntity state = new AutomationSafetyStateEntity();
        state.id = 1;
        state.uncertainBrokerState = false;
        state.reason = "";
        state.updatedAt = OffsetDateTime.now();
        return state;
    }

    public boolean uncertainBrokerState() {
        return uncertainBrokerState;
    }

    public boolean uncertainForTradingDate(OffsetDateTime now) {
        ZoneId india = ZoneId.of("Asia/Kolkata");
        return uncertainBrokerState
                && !updatedAt
                        .atZoneSameInstant(india)
                        .toLocalDate()
                        .isBefore(now.atZoneSameInstant(india).toLocalDate());
    }

    public void markUncertain(String value) {
        uncertainBrokerState = true;
        reason = value == null ? "unknown" : value;
        updatedAt = OffsetDateTime.now();
    }

    public void clear() {
        uncertainBrokerState = false;
        reason = "";
        updatedAt = OffsetDateTime.now();
    }

    public OffsetDateTime updatedAt() {
        return updatedAt;
    }

    public String reason() {
        return reason;
    }
}
