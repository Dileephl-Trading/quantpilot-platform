package com.dileephl.marketscanner.service;

import com.dileephl.marketscanner.config.ScannerProperties;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Component
public class SignalEngine {

    private final ScannerProperties properties;

    public SignalEngine(ScannerProperties properties) {
        properties.validate();
        this.properties = properties;
    }

    public TradeSignal evaluate(String symbol, List<Candle> input) {
        return evaluate(symbol, input, properties.settings());
    }

    public TradeSignal evaluate(
            String symbol, List<Candle> input, ScannerProperties.Settings settings) {
        if (input == null || input.size() < settings.minimumCandles()) {
            throw new IllegalArgumentException(
                    "At least " + settings.minimumCandles() + " five-minute candles are required");
        }

        List<Candle> candles =
                input.stream().sorted(Comparator.comparing(Candle::timestamp)).toList();
        Candle current = candles.getLast();
        BigDecimal openingHigh =
                candles.subList(0, settings.openingRangeCandles()).stream()
                        .map(Candle::high)
                        .max(Comparator.naturalOrder())
                        .orElseThrow();
        BigDecimal openingLow =
                candles.subList(0, settings.openingRangeCandles()).stream()
                        .map(Candle::low)
                        .min(Comparator.naturalOrder())
                        .orElseThrow();
        BigDecimal vwap = sessionVwap(candles);
        BigDecimal averageVolume =
                candles
                        .subList(candles.size() - 1 - settings.volumeLookback(), candles.size() - 1)
                        .stream()
                        .map(candle -> BigDecimal.valueOf(candle.volume()))
                        .reduce(BigDecimal.ZERO, BigDecimal::add)
                        .divide(
                                BigDecimal.valueOf(settings.volumeLookback()),
                                2,
                                RoundingMode.HALF_UP);
        BigDecimal threshold = averageVolume.multiply(settings.volumeMultiplier());
        boolean volumeConfirmed = BigDecimal.valueOf(current.volume()).compareTo(threshold) >= 0;

        List<String> reasons = new ArrayList<>();
        reasons.add("VWAP=" + vwap);
        reasons.add("Opening range=" + openingLow + "–" + openingHigh);
        reasons.add("Volume confirmation=" + volumeConfirmed);

        if (!settings.enabled()) {
            reasons.add("Strategy is disabled by configuration");
            return new TradeSignal(
                    symbol,
                    SignalType.NO_TRADE,
                    current.close(),
                    vwap,
                    openingHigh,
                    openingLow,
                    averageVolume,
                    threshold,
                    null,
                    List.copyOf(reasons));
        }

        if (current.close().compareTo(openingHigh) > 0
                && current.close().compareTo(vwap) > 0
                && volumeConfirmed) {
            reasons.add("Breakout is above opening range and VWAP");
            return new TradeSignal(
                    symbol,
                    SignalType.WATCH_LONG,
                    current.close(),
                    vwap,
                    openingHigh,
                    openingLow,
                    averageVolume,
                    threshold,
                    openingHigh,
                    List.copyOf(reasons));
        }
        if (current.close().compareTo(openingLow) < 0
                && current.close().compareTo(vwap) < 0
                && volumeConfirmed) {
            reasons.add("Breakdown is below opening range and VWAP");
            return new TradeSignal(
                    symbol,
                    SignalType.WATCH_SHORT,
                    current.close(),
                    vwap,
                    openingHigh,
                    openingLow,
                    averageVolume,
                    threshold,
                    openingLow,
                    List.copyOf(reasons));
        }

        reasons.add("No aligned, volume-confirmed opening-range setup");
        return new TradeSignal(
                symbol,
                SignalType.NO_TRADE,
                current.close(),
                vwap,
                openingHigh,
                openingLow,
                averageVolume,
                threshold,
                null,
                List.copyOf(reasons));
    }

    public static BigDecimal sessionVwap(List<Candle> candles) {
        BigDecimal numerator = BigDecimal.ZERO;
        long totalVolume = 0;
        for (Candle candle : candles) {
            numerator =
                    numerator.add(
                            candle.typicalPrice().multiply(BigDecimal.valueOf(candle.volume())));
            totalVolume += candle.volume();
        }
        if (totalVolume <= 0) {
            throw new IllegalArgumentException("Total volume must be positive");
        }
        return numerator.divide(BigDecimal.valueOf(totalVolume), 2, RoundingMode.HALF_UP);
    }

    public record Candle(
            OffsetDateTime timestamp,
            BigDecimal open,
            BigDecimal high,
            BigDecimal low,
            BigDecimal close,
            long volume) {
        public BigDecimal typicalPrice() {
            return high.add(low).add(close).divide(BigDecimal.valueOf(3), 6, RoundingMode.HALF_UP);
        }
    }

    public enum SignalType {
        WATCH_LONG,
        WATCH_SHORT,
        NO_TRADE
    }

    public record TradeSignal(
            String symbol,
            SignalType type,
            BigDecimal referencePrice,
            BigDecimal vwap,
            BigDecimal openingRangeHigh,
            BigDecimal openingRangeLow,
            BigDecimal averageVolume,
            BigDecimal volumeThreshold,
            BigDecimal invalidationReference,
            List<String> reasons) {}
}
