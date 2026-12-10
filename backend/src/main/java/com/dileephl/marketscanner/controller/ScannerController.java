package com.dileephl.marketscanner.controller;

import com.dileephl.marketscanner.config.ScannerProperties;
import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.service.ScannerSettingsService;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping("/api/v1/scanner")
public class ScannerController {

    private final ScannerProperties properties;
    private final ScannerSettingsService scannerSettings;

    public ScannerController(ScannerProperties properties, ScannerSettingsService scannerSettings) {
        this.properties = properties;
        this.scannerSettings = scannerSettings;
    }

    @GetMapping("/config")
    public ResponseEntity<ScannerConfigView> config() {
        var settings = properties.settings();
        return ResponseEntity.ok(
                new ScannerConfigView(
                        settings.enabled(),
                        settings.candleInterval(),
                        settings.openingRangeCandles(),
                        settings.volumeLookback(),
                        settings.volumeMultiplier(),
                        settings.minimumCandles(),
                        properties.getGroups()));
    }

    @PutMapping("/config")
    public ResponseEntity<ScannerConfigView> update(@RequestBody UpdateScannerConfig request) {
        if (request == null)
            throw new IllegalArgumentException("Scanner configuration is required");
        scannerSettings.save(
                new ScannerProperties.Settings(
                        request.enabled(),
                        request.candleInterval() == null
                                ? CandleInterval.FIVE_MINUTE
                                : request.candleInterval(),
                        request.openingRangeCandles(),
                        request.volumeLookback(),
                        request.volumeMultiplier(),
                        request.minimumCandles()));
        return config();
    }

    public record ScannerConfigView(
            boolean enabled,
            CandleInterval candleInterval,
            int openingRangeCandles,
            int volumeLookback,
            BigDecimal volumeMultiplier,
            int minimumCandles,
            Map<String, Set<String>> groups) {}

    public record UpdateScannerConfig(
            boolean enabled,
            CandleInterval candleInterval,
            int openingRangeCandles,
            int volumeLookback,
            BigDecimal volumeMultiplier,
            int minimumCandles) {}
}
