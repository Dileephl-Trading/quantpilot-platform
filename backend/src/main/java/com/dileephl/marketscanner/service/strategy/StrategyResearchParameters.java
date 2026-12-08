package com.dileephl.marketscanner.service.strategy;

import com.dileephl.marketscanner.config.AutomatedExecutionProperties;
import com.dileephl.marketscanner.config.MarketSessionProperties;
import com.dileephl.marketscanner.config.ScannerProperties;
import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.model.TradingProfile;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;

record StrategyResearchParameters(
        ScannerProperties scanner,
        ZoneId zone,
        LocalTime open,
        LocalTime entryStart,
        LocalTime entryCutoff,
        LocalTime cancelPending,
        LocalTime squareOff,
        TradingProfile profile,
        long maxQuantity,
        BigDecimal targetMultiple,
        boolean baselineMarketOrder,
        BigDecimal costBps) {

    static final Duration BAR = Duration.ofMinutes(5);
    static final Duration ENTRY_LIFETIME = Duration.ofMinutes(2);
    static final int RETEST_BARS = 3;
    static final int MIN_VOLUME_SESSIONS = 5;
    static final int MAX_VOLUME_SESSIONS = 20;

    static StrategyResearchParameters snapshot(
            ScannerProperties scanner,
            MarketSessionProperties session,
            AutomatedExecutionProperties execution,
            TradingProfile profile,
            BigDecimal costBps) {
        if (scanner.getCandleInterval() != CandleInterval.FIVE_MINUTE) {
            throw new IllegalStateException("Strategy research uses five-minute scanner settings");
        }
        ScannerProperties copy = new ScannerProperties();
        copy.setOpeningRangeCandles(scanner.getOpeningRangeCandles());
        copy.setMinimumCandles(scanner.getMinimumCandles());
        copy.setVolumeLookback(scanner.getVolumeLookback());
        copy.setVolumeMultiplier(scanner.getVolumeMultiplier());
        copy.validate();
        return new StrategyResearchParameters(
                copy,
                ZoneId.of(session.getZoneId()),
                session.getOpen(),
                session.getNewEntryStart(),
                session.getNewEntryCutoff(),
                session.getCancelPendingAt(),
                session.getSquareOffAt(),
                profile,
                execution.getMaxOrderQuantity(),
                execution.getTargetRiskReward(),
                "MARKET".equals(execution.getOrderType()),
                costBps);
    }

    BigDecimal friction(BigDecimal price) {
        return price.multiply(costBps).movePointLeft(4);
    }
}
