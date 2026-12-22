package com.dileephl.marketscanner.service.live;

import com.dileephl.marketscanner.config.AutomatedExecutionProperties;
import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.config.LiveExecutionProperties;
import com.dileephl.marketscanner.config.MarketSessionProperties;
import com.dileephl.marketscanner.dto.WatchTrialView;
import com.dileephl.marketscanner.dto.WatchTrialView.PastResult;
import com.dileephl.marketscanner.dto.WatchTrialView.Score;
import com.dileephl.marketscanner.dto.WatchTrialView.StrategyRow;
import com.dileephl.marketscanner.dto.WatchTrialView.Suggestion;
import com.dileephl.marketscanner.integration.marketdata.MarketDataProvider;
import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.TradingProfileService;
import com.dileephl.marketscanner.service.live.ManualPullbackRules.Strategy;
import com.dileephl.marketscanner.service.live.SuggestionOutcome.Result;
import com.dileephl.marketscanner.service.live.SuggestionOutcome.Status;
import com.dileephl.marketscanner.service.live.WatchTrialStore.Row;
import com.dileephl.marketscanner.service.live.WatchTrialStore.Trial;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps score of the watch suggestions for ten trading sessions. It reads prices and writes its own
 * tables. It has no access to order routing.
 */
@Slf4j
@Service
public class WatchTrialService {
    static final int SESSIONS = 10;
    private static final long NIFTY_50 = 256265;
    /** Enough calendar days for a swing suggestion's ten sessions, and within Kite's one-minute limit. */
    private static final int SWING_DAYS = 25;

    /**
     * The same rules and scoring on the 50 most traded NSE stocks of each year, 2 January 2023 to
     * 13 November 2026. The pullbacks traded three times in total, which is too few to judge.
     */
    private static final Map<Strategy, PastResult> PAST = Map.of(
            Strategy.OPENING_VOLUME_BREAKOUT, new PastResult(2103, 44, new BigDecimal("-39")),
            Strategy.CONFIRMED_RETEST, new PastResult(145, 35, new BigDecimal("-38")));

    private final WatchTrialStore store;
    private final MarketDataProvider marketData;
    private final MarketSessionService sessions;
    private final MarketSessionProperties hours;
    private final TradingProfileService profiles;
    private final KiteConnectProperties kite;
    private final LiveExecutionProperties liveExecution;
    private final AutomatedExecutionProperties automation;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "quantpilot-watch-trial");
        thread.setDaemon(true);
        return thread;
    });
    private volatile String message;

    @Autowired
    public WatchTrialService(WatchTrialStore store, MarketDataProvider marketData, MarketSessionService sessions,
            MarketSessionProperties hours, TradingProfileService profiles, KiteConnectProperties kite,
            LiveExecutionProperties liveExecution, AutomatedExecutionProperties automation) {
        this(store, marketData, sessions, hours, profiles, kite, liveExecution, automation,
                Clock.system(ZoneId.of(hours.getZoneId())));
    }

    WatchTrialService(WatchTrialStore store, MarketDataProvider marketData, MarketSessionService sessions,
            MarketSessionProperties hours, TradingProfileService profiles, KiteConnectProperties kite,
            LiveExecutionProperties liveExecution, AutomatedExecutionProperties automation, Clock clock) {
        this.store = store;
        this.marketData = marketData;
        this.sessions = sessions;
        this.hours = hours;
        this.profiles = profiles;
        this.kite = kite;
        this.liveExecution = liveExecution;
        this.automation = automation;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 300_000L, initialDelay = 60_000L)
    void scheduledUpdate() {
        if (!kite.isMarketDataEnabled() || !running.compareAndSet(false, true)) return;
        worker.submit(() -> {
            try {
                update();
                message = null;
            } catch (RuntimeException error) {
                message = "Results are waiting for prices: " + error.getMessage();
                log.warn("Watch trial update did not complete: {}", error.getMessage());
            } finally {
                running.set(false);
            }
        });
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }

    public WatchTrialView restart() {
        begin();
        return view();
    }

    /** Counts from today while the session can still be followed in full, otherwise from the next one. */
    private Trial begin() {
        var now = OffsetDateTime.now(clock);
        LocalDate start = now.toLocalDate();
        if (!sessions.isTradingDate(start) || !now.toLocalTime().isBefore(hours.getNewEntryStart())) {
            start = nextSession(start);
        }
        LocalDate end = start;
        for (int i = 1; i < SESSIONS; i++) end = nextSession(end);
        store.begin(start, end);
        return store.trial().orElseThrow();
    }

    private LocalDate nextSession(LocalDate date) {
        do date = date.plusDays(1); while (!sessions.isTradingDate(date));
        return date;
    }

    void update() {
        Trial trial = store.trial().orElseGet(this::begin);
        var now = OffsetDateTime.now(clock);
        boolean open = sessions.isOpenNow();
        RuntimeException failure = null;
        for (Row row : store.unsettled(marketData.providerName(), startOf(trial.startedOn()),
                startOf(trial.endsOn().plusDays(1)))) {
            boolean swing = row.setup().strategy() == Strategy.SWING_PULLBACK;
            // An open swing trade lasts days, so one look after each close is enough.
            if (swing && row.result() != null && (open || checkedSinceClose(row, now))) continue;
            try {
                store.save(row, evaluate(row, now, swing), now);
            } catch (RuntimeException error) {
                failure = error;
            }
        }
        updateBenchmark(trial, now);
        if (failure != null) throw failure;
    }

    private Result evaluate(Row row, OffsetDateTime now, boolean swing) {
        OffsetDateTime suggestedAt = row.suggestedAt().atZoneSameInstant(clock.getZone()).toOffsetDateTime();
        OffsetDateTime close = suggestedAt.toLocalDate().atTime(hours.getClose())
                .atZone(clock.getZone()).toOffsetDateTime();
        OffsetDateTime last = swing ? close.plusDays(SWING_DAYS) : close;
        // Allow a minute for the provider to publish the day's last candle.
        boolean dayOver = now.isAfter(close.plusMinutes(1));
        List<Candle> minutes = marketData.historicalCandles(row.token(), CandleInterval.MINUTE,
                suggestedAt.withSecond(0).withNano(0), now.isBefore(last) ? now : last)
                .stream().sorted(Comparator.comparing(Candle::timestamp)).toList();
        if (dayOver && minutes.isEmpty()) {
            throw new IllegalStateException("No one-minute prices for " + row.symbol());
        }
        return SuggestionOutcome.evaluate(row.setup(), suggestedAt, minutes, hours.getSquareOffAt(), dayOver);
    }

    private boolean checkedSinceClose(Row row, OffsetDateTime now) {
        LocalDate session = now.toLocalDate();
        if (now.toLocalTime().isBefore(hours.getClose())) session = session.minusDays(1);
        while (!sessions.isTradingDate(session)) session = session.minusDays(1);
        return row.evaluatedAt().isAfter(session.atTime(hours.getClose()).atZone(clock.getZone()).toOffsetDateTime());
    }

    private void updateBenchmark(Trial trial, OffsetDateTime now) {
        LocalDate today = now.toLocalDate();
        // The provider releases a day's candle after midnight.
        if (!today.isAfter(trial.startedOn())
                || (trial.benchmarkOn() != null && !trial.benchmarkOn().isBefore(lastBenchmarkDay(trial, today)))) return;
        List<Candle> daily = marketData.historicalCandles(NIFTY_50, CandleInterval.DAY,
                startOf(trial.startedOn().minusDays(15)), startOf(today)).stream()
                .sorted(Comparator.comparing(Candle::timestamp)).toList();
        Candle before = null;
        Candle latest = null;
        for (Candle candle : daily) {
            LocalDate date = candle.timestamp().toLocalDate();
            if (date.isBefore(trial.startedOn())) before = candle;
            else if (!date.isAfter(trial.endsOn()) && date.isBefore(today)) latest = candle;
        }
        if (before != null && latest != null) {
            store.saveBenchmark(trial.startedOn(), before.close(), latest.close(), latest.timestamp().toLocalDate());
        }
    }

    private LocalDate lastBenchmarkDay(Trial trial, LocalDate today) {
        LocalDate date = today.minusDays(1);
        while (!sessions.isTradingDate(date)) date = date.minusDays(1);
        return date.isAfter(trial.endsOn()) ? trial.endsOn() : date;
    }

    private OffsetDateTime startOf(LocalDate date) {
        return date.atStartOfDay(clock.getZone()).toOffsetDateTime();
    }

    public WatchTrialView view() {
        Trial trial = store.trial().orElse(null);
        List<Row> rows = trial == null ? List.of() : store.suggestions(marketData.providerName(),
                startOf(trial.startedOn()), startOf(trial.endsOn().plusDays(1)));
        BigDecimal benchmark = trial == null || trial.benchmarkStart() == null ? null
                : trial.benchmarkLatest().subtract(trial.benchmarkStart()).movePointRight(2)
                        .divide(trial.benchmarkStart(), 2, RoundingMode.HALF_UP);
        var now = OffsetDateTime.now(clock);
        boolean finished = trial != null && now.isAfter(trial.endsOn().atTime(hours.getClose())
                .atZone(clock.getZone()).toOffsetDateTime());
        return new WatchTrialView(trial == null ? null : trial.startedOn(), trial == null ? null : trial.endsOn(),
                finished, message, orderSettingsOn(), SuggestionOutcome.AMOUNT, score(rows),
                profiles.current().allocatedCapital(), benchmark, trial == null ? null : trial.benchmarkOn(),
                Arrays.stream(Strategy.values())
                        .map(strategy -> new StrategyRow(strategy.name(), score(rows.stream()
                                .filter(row -> row.setup().strategy() == strategy).toList()), PAST.get(strategy)))
                        .sorted(Comparator.comparingInt(row -> row.past() == null ? 0 : -row.past().trades()))
                        .toList(),
                rows.stream().map(WatchTrialService::suggestion).toList());
    }

    private List<String> orderSettingsOn() {
        var names = new ArrayList<String>();
        if (kite.isOrderRoutingEnabled()) names.add("KITE_ORDER_ROUTING_ENABLED");
        if (liveExecution.isEnabled()) names.add("LIVE_EXECUTION_ENABLED");
        if (automation.isEnabled()) names.add("AUTOMATED_EXECUTION_ENABLED");
        return names;
    }

    private static Score score(List<Row> rows) {
        List<Result> traded = rows.stream().map(Row::result)
                .filter(result -> result != null && result.status().traded()).toList();
        return new Score(rows.size(), traded.size(),
                (int) traded.stream().filter(result -> result.status() == Status.OPEN).count(),
                (int) traded.stream().filter(result -> result.netPnl().signum() > 0).count(),
                traded.stream().map(Result::charges).reduce(BigDecimal.ZERO, BigDecimal::add),
                traded.stream().map(Result::netPnl).reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    private static Suggestion suggestion(Row row) {
        var setup = row.setup();
        var result = row.result() == null ? Result.untraded(Status.WAITING) : row.result();
        return new Suggestion(row.suggestedAt(), row.symbol(), setup.side() == OrderSide.BUY ? "WATCH_LONG" : "WATCH_SHORT",
                setup.strategy().name(), setup.entryLow(), setup.entryHigh(), setup.stop(), setup.target(),
                result.status().name(), result.entry(), result.exit(), result.exitedAt(), result.quantity(),
                result.charges(), result.netPnl());
    }
}
