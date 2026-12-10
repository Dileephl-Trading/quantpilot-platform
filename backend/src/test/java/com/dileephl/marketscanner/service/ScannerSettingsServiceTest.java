package com.dileephl.marketscanner.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.dileephl.marketscanner.config.ScannerProperties;
import com.dileephl.marketscanner.config.ScannerProperties.Settings;
import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.SignalEngine.SignalType;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

class ScannerSettingsServiceTest {
    private static final BigDecimal THREE = BigDecimal.valueOf(3);
    private static final Settings SAVED =
            new Settings(true, CandleInterval.FIVE_MINUTE, 6, 5, THREE, 12);

    @Test
    void springScannerUsesSavedSettingsImmediatelyAndAfterRestore() {
        var properties = new ScannerProperties();
        var database = mock(JdbcTemplate.class);
        var service = new ScannerSettingsService(properties, database);

        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(ScannerProperties.class, () -> properties);
            context.register(SignalEngine.class);
            context.refresh();
            var scanner = context.getBean(SignalEngine.class);
            var candles = candles();
            assertThat(scanner.evaluate("SBIN", candles).type()).isEqualTo(SignalType.WATCH_LONG);

            service.save(SAVED);
            verify(database)
                    .update(
                            anyString(),
                            eq(true),
                            eq("FIVE_MINUTE"),
                            eq(6),
                            eq(5),
                            eq(THREE),
                            eq(12));
            var signal = scanner.evaluate("SBIN", candles);
            assertThat(signal.type()).isEqualTo(SignalType.NO_TRADE);
            assertThat(signal.volumeThreshold()).isEqualByComparingTo("300");

            var restarted = new ScannerProperties();
            when(database.query(anyString(), ArgumentMatchers.<RowMapper<Settings>>any()))
                    .thenReturn(List.of(SAVED));
            new ScannerSettingsService(restarted, database).restore();
            assertThat(new SignalEngine(restarted).evaluate("SBIN", candles).type())
                    .isEqualTo(SignalType.NO_TRADE);
        }
    }

    @Test
    void invalidSettingsLeaveTheRunningScannerAndDatabaseUntouched() {
        var properties = new ScannerProperties();
        var database = mock(JdbcTemplate.class);
        var service = new ScannerSettingsService(properties, database);
        var invalid = new Settings(true, CandleInterval.FIVE_MINUTE, 6, 5, THREE, 2);

        assertThatThrownBy(() -> service.save(invalid))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(properties.getVolumeMultiplier()).isEqualByComparingTo("1.50");
        verifyNoInteractions(database);
    }

    private List<Candle> candles() {
        var candles = new ArrayList<Candle>();
        var start = OffsetDateTime.parse("2026-12-10T09:15:00+05:30");
        for (int i = 0; i < 11; i++) {
            candles.add(
                    new Candle(
                            start.plusMinutes(i * 5L),
                            BigDecimal.valueOf(99),
                            BigDecimal.valueOf(100),
                            BigDecimal.valueOf(99),
                            BigDecimal.valueOf(99),
                            100));
        }
        candles.add(
                new Candle(
                        start.plusMinutes(55),
                        BigDecimal.valueOf(100),
                        BigDecimal.valueOf(101),
                        BigDecimal.valueOf(100),
                        BigDecimal.valueOf(101),
                        200));
        return candles;
    }
}
