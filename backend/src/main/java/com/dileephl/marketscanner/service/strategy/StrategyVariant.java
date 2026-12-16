package com.dileephl.marketscanner.service.strategy;

public enum StrategyVariant {
    CURRENT_SCANNER,
    FRESH_BREAKOUT,
    CONFIRMED_RETEST,
    FILTERED_RETEST,
    TIME_MATCHED_VOLUME,
    SECTOR_RANKED,
    FAILED_BREAKOUT_REVERSAL,
    FIVE_MINUTE_OPENING_BREAKOUT
}
