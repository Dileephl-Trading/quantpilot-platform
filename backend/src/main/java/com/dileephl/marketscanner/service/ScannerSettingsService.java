package com.dileephl.marketscanner.service;

import com.dileephl.marketscanner.config.ScannerProperties;
import com.dileephl.marketscanner.config.ScannerProperties.Settings;
import com.dileephl.marketscanner.model.CandleInterval;

import jakarta.annotation.PostConstruct;

import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@DependsOnDatabaseInitialization
public class ScannerSettingsService {
    private final ScannerProperties properties;
    private final JdbcTemplate database;

    public ScannerSettingsService(ScannerProperties properties, JdbcTemplate database) {
        this.properties = properties;
        this.database = database;
    }

    @PostConstruct
    void restore() {
        database
                .query(
                        """
                        SELECT enabled, candle_interval, opening_range_candles,
                               volume_lookback, volume_multiplier, minimum_candles
                        FROM scanner_settings WHERE id = 1
                        """,
                        (row, index) ->
                                new Settings(
                                        row.getBoolean("enabled"),
                                        CandleInterval.valueOf(row.getString("candle_interval")),
                                        row.getInt("opening_range_candles"),
                                        row.getInt("volume_lookback"),
                                        row.getBigDecimal("volume_multiplier"),
                                        row.getInt("minimum_candles")))
                .stream()
                .findFirst()
                .ifPresent(properties::apply);
    }

    public synchronized void save(Settings settings) {
        settings.validate();
        database.update(
                """
                INSERT INTO scanner_settings (id, enabled, candle_interval, opening_range_candles,
                                              volume_lookback, volume_multiplier, minimum_candles)
                VALUES (1, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (id) DO UPDATE SET enabled = EXCLUDED.enabled,
                    candle_interval = EXCLUDED.candle_interval,
                    opening_range_candles = EXCLUDED.opening_range_candles,
                    volume_lookback = EXCLUDED.volume_lookback,
                    volume_multiplier = EXCLUDED.volume_multiplier,
                    minimum_candles = EXCLUDED.minimum_candles
                """,
                settings.enabled(),
                settings.candleInterval().name(),
                settings.openingRangeCandles(),
                settings.volumeLookback(),
                settings.volumeMultiplier(),
                settings.minimumCandles());
        properties.apply(settings);
    }
}
