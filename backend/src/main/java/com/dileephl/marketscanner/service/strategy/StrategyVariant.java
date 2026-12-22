package com.dileephl.marketscanner.service.strategy;

public enum StrategyVariant {
    CURRENT_SCANNER,
    FRESH_BREAKOUT,
    CONFIRMED_RETEST,
    RETEST_STRUCTURE_STOP,
    TIME_MATCHED_VOLUME,
    SECTOR_RANKED,
    FAILED_BREAKOUT_REVERSAL,
    VWAP_PULLBACK,
    DONCHIAN_BREAKOUT,
    VWAP_CROSSOVER,
    INSIDE_BAR_BREAKOUT,
    EMA_CROSSOVER,
    RSI_RECOVERY,
    FIVE_MINUTE_OPENING_BREAKOUT,
    OPENING_VOLUME_RANKED_BREAKOUT,
    RELATIVE_STRENGTH_CONTINUATION,
    PRICE_SHOCK_REVERSAL;

    boolean replayOnly() {
        return openingRangeBreakout() || shortHorizon();
    }

    boolean shortHorizon() {
        return holdingMinutes() > 0;
    }

    int holdingMinutes() {
        return switch (this) {
            case RELATIVE_STRENGTH_CONTINUATION -> 30;
            case PRICE_SHOCK_REVERSAL -> 20;
            default -> 0;
        };
    }

    boolean limitEntry() {
        return this != CURRENT_SCANNER && !openingRangeBreakout() && !shortHorizon();
    }

    boolean openingRangeBreakout() {
        return this == FIVE_MINUTE_OPENING_BREAKOUT || this == OPENING_VOLUME_RANKED_BREAKOUT;
    }
}
