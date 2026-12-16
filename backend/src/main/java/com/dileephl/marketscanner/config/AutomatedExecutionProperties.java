package com.dileephl.marketscanner.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

/** Explicit, fail-closed controls for signal-to-order automation. */
@ConfigurationProperties(prefix = "scanner.execution")
public class AutomatedExecutionProperties {
    public static final Duration ENTRY_LIFETIME = Duration.ofMinutes(2);

    private boolean enabled;
    private long statusPollMs = 5000;
    private int maxSignalAgeSeconds = 60;
    private long maxOrderQuantity = 1;
    private QuantityMode quantityMode = QuantityMode.CAPPED;
    private String orderType = "LIMIT";
    private BigDecimal targetRiskReward = new BigDecimal("2.0");

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public long getStatusPollMs() {
        return statusPollMs;
    }

    public void setStatusPollMs(long statusPollMs) {
        this.statusPollMs = statusPollMs;
    }

    public int getMaxSignalAgeSeconds() {
        return maxSignalAgeSeconds;
    }

    public void setMaxSignalAgeSeconds(int value) {
        maxSignalAgeSeconds = value;
    }

    public long getMaxOrderQuantity() {
        return maxOrderQuantity;
    }

    public void setMaxOrderQuantity(long value) {
        maxOrderQuantity = value;
    }

    public QuantityMode getQuantityMode() {
        return quantityMode;
    }

    public void setQuantityMode(QuantityMode value) {
        quantityMode = value;
    }

    public Long orderQuantityCap() {
        return quantityMode == QuantityMode.RISK_BASED ? null : maxOrderQuantity;
    }

    public long sizeOrder(long riskAndCapitalQuantity) {
        Long cap = orderQuantityCap();
        return cap == null ? riskAndCapitalQuantity : Math.min(riskAndCapitalQuantity, cap);
    }

    public String getOrderType() {
        return orderType;
    }

    public void setOrderType(String value) {
        orderType = value == null ? "LIMIT" : value.trim().toUpperCase();
    }

    public BigDecimal getTargetRiskReward() {
        return targetRiskReward;
    }

    public void setTargetRiskReward(BigDecimal value) {
        targetRiskReward = value == null ? new BigDecimal("2.0") : value;
    }

    public void validate() {
        if (statusPollMs < 1000
                || maxSignalAgeSeconds <= 0
                || quantityMode == null
                || (quantityMode == QuantityMode.CAPPED && maxOrderQuantity <= 0)
                || !List.of("LIMIT", "MARKET").contains(orderType)
                || targetRiskReward.signum() <= 0
                || targetRiskReward.compareTo(BigDecimal.TEN) > 0) {
            throw new IllegalArgumentException("Invalid automated execution configuration");
        }
    }

    public enum QuantityMode {
        CAPPED,
        RISK_BASED
    }
}
