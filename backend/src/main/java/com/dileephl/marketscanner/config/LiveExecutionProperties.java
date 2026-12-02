package com.dileephl.marketscanner.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Controls whether live order routing is armed. */
@ConfigurationProperties(prefix = "scanner.live-execution")
public class LiveExecutionProperties {
    private boolean enabled;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
