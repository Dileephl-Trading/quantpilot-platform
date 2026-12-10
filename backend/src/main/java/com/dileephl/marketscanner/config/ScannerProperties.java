package com.dileephl.marketscanner.config;

import com.dileephl.marketscanner.model.CandleInterval;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Configurable strategy and symbol-group settings. */
@ConfigurationProperties(prefix = "scanner.strategy")
public class ScannerProperties {
    private volatile Settings settings =
            new Settings(true, CandleInterval.FIVE_MINUTE, 6, 5, new BigDecimal("1.50"), 12);
    private Map<String, Set<String>> groups = new LinkedHashMap<>();

    public Settings settings() {
        return settings;
    }

    public void apply(Settings updated) {
        updated.validate();
        settings = updated;
    }

    public boolean isEnabled() {
        return settings.enabled();
    }

    public void setEnabled(boolean value) {
        settings =
                new Settings(
                        value,
                        settings.candleInterval(),
                        settings.openingRangeCandles(),
                        settings.volumeLookback(),
                        settings.volumeMultiplier(),
                        settings.minimumCandles());
    }

    public CandleInterval getCandleInterval() {
        return settings.candleInterval();
    }

    public void setCandleInterval(CandleInterval value) {
        settings =
                new Settings(
                        settings.enabled(),
                        value == null ? CandleInterval.FIVE_MINUTE : value,
                        settings.openingRangeCandles(),
                        settings.volumeLookback(),
                        settings.volumeMultiplier(),
                        settings.minimumCandles());
    }

    public int getOpeningRangeCandles() {
        return settings.openingRangeCandles();
    }

    public void setOpeningRangeCandles(int value) {
        settings =
                new Settings(
                        settings.enabled(),
                        settings.candleInterval(),
                        value,
                        settings.volumeLookback(),
                        settings.volumeMultiplier(),
                        settings.minimumCandles());
    }

    public int getVolumeLookback() {
        return settings.volumeLookback();
    }

    public void setVolumeLookback(int value) {
        settings =
                new Settings(
                        settings.enabled(),
                        settings.candleInterval(),
                        settings.openingRangeCandles(),
                        value,
                        settings.volumeMultiplier(),
                        settings.minimumCandles());
    }

    public BigDecimal getVolumeMultiplier() {
        return settings.volumeMultiplier();
    }

    public void setVolumeMultiplier(BigDecimal value) {
        settings =
                new Settings(
                        settings.enabled(),
                        settings.candleInterval(),
                        settings.openingRangeCandles(),
                        settings.volumeLookback(),
                        value,
                        settings.minimumCandles());
    }

    public int getMinimumCandles() {
        return settings.minimumCandles();
    }

    public void setMinimumCandles(int value) {
        settings =
                new Settings(
                        settings.enabled(),
                        settings.candleInterval(),
                        settings.openingRangeCandles(),
                        settings.volumeLookback(),
                        settings.volumeMultiplier(),
                        value);
    }

    public Map<String, Set<String>> getGroups() {
        return groups;
    }

    public void setGroups(Map<String, Set<String>> value) {
        groups = value == null ? new LinkedHashMap<>() : value;
    }

    public void validate() {
        settings.validate();
        groups.replaceAll((name, symbols) -> symbols == null ? new LinkedHashSet<>() : symbols);
    }

    public record Settings(
            boolean enabled,
            CandleInterval candleInterval,
            int openingRangeCandles,
            int volumeLookback,
            BigDecimal volumeMultiplier,
            int minimumCandles) {
        public void validate() {
            if (candleInterval == null
                    || openingRangeCandles < 1
                    || volumeLookback < 1
                    || minimumCandles < (long) openingRangeCandles + volumeLookback + 1
                    || volumeMultiplier == null
                    || volumeMultiplier.signum() <= 0) {
                throw new IllegalArgumentException("Invalid scanner strategy configuration");
            }
        }
    }
}
