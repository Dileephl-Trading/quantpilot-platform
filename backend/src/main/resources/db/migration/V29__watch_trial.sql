-- Scores watch suggestions as if each had been traded by hand. Nothing here is linked to broker orders.
CREATE TABLE watch_trial (
    id SMALLINT PRIMARY KEY CHECK (id = 1),
    started_on DATE NOT NULL,
    ends_on DATE NOT NULL,
    benchmark_start NUMERIC(19, 4),
    benchmark_latest NUMERIC(19, 4),
    benchmark_on DATE
);

CREATE TABLE manual_watch_outcome (
    provider VARCHAR(64) NOT NULL,
    instrument_token BIGINT NOT NULL,
    strategy VARCHAR(40) NOT NULL,
    candle_start TIMESTAMP WITH TIME ZONE NOT NULL,
    status VARCHAR(16) NOT NULL,
    entered_at TIMESTAMP WITH TIME ZONE,
    entry_price NUMERIC(19, 4),
    exited_at TIMESTAMP WITH TIME ZONE,
    exit_price NUMERIC(19, 4),
    quantity BIGINT NOT NULL,
    charges NUMERIC(19, 2),
    net_pnl NUMERIC(19, 2),
    evaluated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (provider, instrument_token, strategy, candle_start),
    FOREIGN KEY (provider, instrument_token, strategy, candle_start)
        REFERENCES manual_watch_setup (provider, instrument_token, strategy, candle_start) ON DELETE CASCADE
);
