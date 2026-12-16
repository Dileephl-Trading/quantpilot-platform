package com.dileephl.marketscanner.service.strategy;

import com.dileephl.marketscanner.config.AutomatedExecutionProperties;
import com.dileephl.marketscanner.config.MarketSessionProperties;
import com.dileephl.marketscanner.config.ScannerProperties;
import com.dileephl.marketscanner.dto.StrategyResearchView.Job;
import com.dileephl.marketscanner.dto.StrategyResearchView.Request;
import com.dileephl.marketscanner.dto.StrategyResearchView.VolumeAudit;
import com.dileephl.marketscanner.dto.StrategyResearchView.VolumeRow;
import com.dileephl.marketscanner.entity.MarketInstrumentEntity;
import com.dileephl.marketscanner.integration.marketdata.MarketDataProvider;
import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.repository.LiveCandleRepository;
import com.dileephl.marketscanner.repository.MarketInstrumentRepository;
import com.dileephl.marketscanner.service.SignalEngine;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.TradingProfileService;

import jakarta.annotation.PreDestroy;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
public class StrategyResearchService {
    private static final int MAX_SYMBOLS = 16;
    private static final int CHUNK_DAYS = 21;
    private static final int WARMUP_DAYS = 40;
    private static final int MAX_DAYS = 366;
    private static final Set<String> SIGNALS = Set.of("WATCH_LONG", "WATCH_SHORT", "NO_TRADE");

    private final MarketDataProvider marketData;
    private final MarketInstrumentRepository instruments;
    private final LiveCandleRepository liveCandles;
    private final TradingProfileService profiles;
    private final ScannerProperties scanner;
    private final MarketSessionProperties session;
    private final AutomatedExecutionProperties execution;
    private final ExecutorService worker =
            Executors.newSingleThreadExecutor(
                    task -> {
                        Thread thread = new Thread(task, "quantpilot-strategy-replay");
                        thread.setDaemon(true);
                        return thread;
                    });
    private volatile Job job = new Job("IDLE", null, null);

    public StrategyResearchService(
            MarketDataProvider marketData,
            MarketInstrumentRepository instruments,
            LiveCandleRepository liveCandles,
            TradingProfileService profiles,
            ScannerProperties scanner,
            MarketSessionProperties session,
            AutomatedExecutionProperties execution) {
        this.marketData = marketData;
        this.instruments = instruments;
        this.liveCandles = liveCandles;
        this.profiles = profiles;
        this.scanner = scanner;
        this.session = session;
        this.execution = execution;
    }

    public synchronized Job start(Request input) {
        if (job.status().equals("RUNNING"))
            throw new IllegalStateException("A strategy replay is already running");
        Request request = validate(input);
        var settings = parameters(request.slippageBps());
        Map<String, Long> tokens = tokens(request.symbols());
        Job started = new Job("RUNNING", "Loading history for " + tokens.size() + " symbols", null);
        job = started;
        worker.submit(() -> run(request, settings, tokens));
        return started;
    }

    public Job status() {
        return job;
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }

    StrategyResearchParameters parameters(BigDecimal bps) {
        return StrategyResearchParameters.snapshot(
                scanner, session, execution, profiles.current(), bps);
    }

    TimeMatchedVolume paperVolume(StrategyResearchParameters settings, Set<String> symbols) {
        LocalDate today = LocalDate.now(settings.zone());
        var start =
                today.minusDays(WARMUP_DAYS)
                        .atTime(settings.open())
                        .atZone(settings.zone())
                        .toOffsetDateTime();
        var end = today.atStartOfDay(settings.zone()).toOffsetDateTime();
        var reference = new TimeMatchedVolume();
        tokens(List.copyOf(symbols))
                .forEach(
                        (symbol, token) ->
                                marketData
                                        .historicalCandles(
                                                token, CandleInterval.FIVE_MINUTE, start, end)
                                        .stream()
                                        .filter(candle -> candle.timestamp().isBefore(end))
                                        .forEach(candle -> reference.record(symbol, candle)));
        return reference;
    }

    private void run(
            Request request, StrategyResearchParameters settings, Map<String, Long> tokens) {
        try {
            var daily = new LinkedHashMap<String, List<Candle>>();
            job = new Job("RUNNING", "Loading daily history for the opening breakout", null);
            for (var entry : tokens.entrySet()) {
                daily.put(
                        entry.getKey(),
                        marketData.historicalCandles(
                                entry.getValue(),
                                CandleInterval.DAY,
                                request.from().minusDays(WARMUP_DAYS)
                                        .atStartOfDay(settings.zone()).toOffsetDateTime(),
                                request.to().atTime(settings.squareOff())
                                        .atZone(settings.zone()).toOffsetDateTime()));
            }
            var replay = new StrategyReplay(request, settings, daily);
            for (LocalDate from = request.from().minusDays(WARMUP_DAYS);
                    !from.isAfter(request.to());
                    from = from.plusDays(CHUNK_DAYS)) {
                LocalDate last = from.plusDays(CHUNK_DAYS - 1L);
                LocalDate to = last.isAfter(request.to()) ? request.to() : last;
                job = new Job("RUNNING", "Replaying " + from + " through " + to, null);
                var history = new LinkedHashMap<String, List<Candle>>();
                for (var entry : tokens.entrySet()) {
                    history.put(
                            entry.getKey(),
                            marketData.historicalCandles(
                                    entry.getValue(),
                                    CandleInterval.MINUTE,
                                    from.atTime(settings.open())
                                            .atZone(settings.zone())
                                            .toOffsetDateTime(),
                                    to.atTime(settings.squareOff().plusMinutes(1))
                                            .atZone(settings.zone())
                                            .toOffsetDateTime()));
                }
                replay.acceptChunk(history);
            }
            var report = replay.report();
            var first = report.strategies().getFirst();
            if (first.development().sessions() == 0 || first.validation().sessions() == 0) {
                job =
                        new Job(
                                "FAILED",
                                "Kite returned no sessions in one of the two date ranges",
                                report);
                return;
            }
            job = new Job("COMPLETE", null, report);
        } catch (IllegalArgumentException | IllegalStateException error) {
            job = new Job("FAILED", error.getMessage(), null);
        } catch (RuntimeException error) {
            log.warn("Strategy replay failed", error);
            job = new Job("FAILED", "The strategy replay failed", null);
        }
    }

    public VolumeAudit compareVolume(String inputSymbol, LocalDate date) {
        String symbol = normalizeSymbol(inputSymbol);
        ZoneId zone = ZoneId.of(session.getZoneId());
        LocalDate today = LocalDate.now(zone);
        if (date == null || date.isAfter(today) || date.isBefore(today.minusDays(6))) {
            throw new IllegalArgumentException("Select a date within the last seven calendar days");
        }
        long token = tokens(List.of(symbol)).get(symbol);
        var from = date.atTime(session.getOpen()).atZone(zone).toOffsetDateTime();
        var until = date.atTime(session.getClose()).atZone(zone).toOffsetDateTime();
        var recorded =
                liveCandles
                        .findByProviderAndInstrumentTokenAndCandleStartGreaterThanEqualAndCandleStartLessThanOrderByCandleStartAsc(
                                marketData.providerName(), token, from, until);
        if (recorded.isEmpty()) return new VolumeAudit(symbol, date, 0, 0, 0, 0, 0, List.of());

        var settings = parameters(BigDecimal.ZERO);
        var historical =
                marketData
                        .historicalCandles(token, CandleInterval.FIVE_MINUTE, from, until)
                        .stream()
                        .sorted(Comparator.comparing(Candle::timestamp))
                        .toList();
        var providerBars = new LinkedHashMap<Instant, Candle>();
        var evaluations = new LinkedHashMap<Instant, String>();
        List<Candle> sessionCandles = new ArrayList<>();
        var engine = new SignalEngine(settings.scanner());
        for (Candle candle : historical) {
            if (candle.timestamp().isBefore(from) || !candle.timestamp().isBefore(until)) continue;
            sessionCandles.add(candle);
            var key = candle.timestamp().toInstant();
            providerBars.put(key, candle);
            if (sessionCandles.size() >= settings.scanner().getMinimumCandles()
                    && sessionCandles.stream().anyMatch(item -> item.volume() > 0)) {
                evaluations.put(key, engine.evaluate(symbol, sessionCandles).type().name());
            }
        }

        List<VolumeRow> rows =
                recorded.stream()
                        .map(
                                row -> {
                                    var key = row.getCandleStart().toInstant();
                                    var candle = providerBars.get(key);
                                    return new VolumeRow(
                                            row.getCandleStart(),
                                            row.getVolume(),
                                            candle == null ? null : candle.volume(),
                                            row.getEvaluationType(),
                                            evaluations.get(key));
                                })
                        .toList();
        int matched = (int) rows.stream().filter(row -> row.historicalVolume() != null).count();
        int volumeDifferences =
                (int)
                        rows.stream()
                                .filter(
                                        row ->
                                                row.historicalVolume() != null
                                                        && row.recordedVolume()
                                                                != row.historicalVolume())
                                .count();
        var comparable =
                rows.stream()
                        .filter(
                                row ->
                                        SIGNALS.contains(row.recordedSignal())
                                                && row.historicalSignal() != null)
                        .toList();
        int changed =
                (int)
                        comparable.stream()
                                .filter(row -> !row.recordedSignal().equals(row.historicalSignal()))
                                .count();
        return new VolumeAudit(
                symbol,
                date,
                rows.size(),
                matched,
                volumeDifferences,
                comparable.size(),
                changed,
                rows);
    }

    private Request validate(Request input) {
        if (input == null
                || input.symbols() == null
                || input.symbols().isEmpty()
                || input.symbols().size() > MAX_SYMBOLS) {
            throw new IllegalArgumentException(
                    "Enter between 1 and " + MAX_SYMBOLS + " NSE symbols");
        }
        List<String> symbols =
                input.symbols().stream().map(this::normalizeSymbol).distinct().toList();
        LocalDate today = LocalDate.now(ZoneId.of(session.getZoneId()));
        if (input.from() == null
                || input.to() == null
                || input.validationFrom() == null
                || !input.to().isBefore(today)
                || !input.validationFrom().isAfter(input.from())
                || input.validationFrom().isAfter(input.to())
                || ChronoUnit.DAYS.between(input.from(), input.to()) >= MAX_DAYS) {
            throw new IllegalArgumentException(
                    "Use up to " + MAX_DAYS + " past calendar days with a later validation start");
        }
        BigDecimal bps = input.slippageBps() == null ? BigDecimal.valueOf(3) : input.slippageBps();
        if (bps.signum() < 0 || bps.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException(
                    "Slippage must be between 0 and 100 basis points per side");
        }
        return new Request(symbols, input.from(), input.to(), input.validationFrom(), bps);
    }

    private String normalizeSymbol(String raw) {
        String symbol = Objects.toString(raw, "").trim().toUpperCase(Locale.ROOT);
        if (!symbol.matches("[A-Z0-9&._-]{1,40}"))
            throw new IllegalArgumentException("Enter a valid NSE symbol");
        return symbol;
    }

    private Map<String, Long> tokens(List<String> symbols) {
        var available =
                instruments
                        .findByProviderAndExchangeAndTradingsymbolIn(
                                marketData.providerName(), "NSE", symbols)
                        .stream()
                        .filter(item -> "EQ".equals(item.getInstrumentType()))
                        .collect(
                                Collectors.toMap(
                                        MarketInstrumentEntity::getTradingsymbol,
                                        Function.identity()));
        Map<String, Long> result = new LinkedHashMap<>();
        for (String symbol : symbols) {
            MarketInstrumentEntity item = available.get(symbol);
            if (item == null)
                throw new IllegalArgumentException(
                        "Sync NSE instruments or check symbol " + symbol);
            result.put(symbol, item.getInstrumentToken());
        }
        return result;
    }
}
