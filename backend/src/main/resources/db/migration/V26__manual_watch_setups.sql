CREATE TABLE manual_watch_setup (
    provider VARCHAR(64) NOT NULL,
    instrument_token BIGINT NOT NULL,
    symbol VARCHAR(40) NOT NULL,
    strategy VARCHAR(40) NOT NULL,
    timeframe VARCHAR(12) NOT NULL,
    candle_start TIMESTAMP WITH TIME ZONE NOT NULL,
    signal_type VARCHAR(20) NOT NULL,
    qualified_at TIMESTAMP WITH TIME ZONE NOT NULL,
    reference_price NUMERIC(19, 4) NOT NULL,
    entry_low NUMERIC(19, 4) NOT NULL,
    entry_high NUMERIC(19, 4) NOT NULL,
    stop_loss NUMERIC(19, 4) NOT NULL,
    target_price NUMERIC(19, 4) NOT NULL,
    reward_to_risk NUMERIC(12, 2) NOT NULL,
    PRIMARY KEY (provider, instrument_token, strategy, candle_start)
);

CREATE INDEX ix_manual_watch_setup_qualified ON manual_watch_setup (qualified_at DESC);
