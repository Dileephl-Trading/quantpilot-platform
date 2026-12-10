CREATE TABLE scanner_settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    enabled BOOLEAN NOT NULL,
    candle_interval VARCHAR(20) NOT NULL,
    opening_range_candles INTEGER NOT NULL,
    volume_lookback INTEGER NOT NULL,
    volume_multiplier NUMERIC NOT NULL,
    minimum_candles INTEGER NOT NULL
);
