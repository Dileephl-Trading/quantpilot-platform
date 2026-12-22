package com.dileephl.marketscanner.service.live;

import com.dileephl.marketscanner.dto.WatchAlertView;
import com.dileephl.marketscanner.integration.marketdata.MarketDataProvider;
import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.model.LiveMarketTick;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.live.ManualPullbackRules.Setup;
import com.dileephl.marketscanner.service.live.ManualPullbackRules.Strategy;
import com.dileephl.marketscanner.service.strategy.OpeningRangeRetest;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Slf4j
@Service
public class ManualSetupService {
    private static final ZoneOffset INDIA = ZoneOffset.ofHoursMinutes(5, 30);
    private static final LocalTime OPEN = LocalTime.of(9, 15);
    /** Lets the provider publish the first five-minute candle. */
    private static final LocalTime LEADERS_READY = LocalTime.of(9, 20, 10);
    /** Fourteen earlier sessions, with room for weekends and holidays. */
    private static final int LEADER_HISTORY_DAYS = 35;

    private final JdbcTemplate database;
    private final MarketDataProvider marketData;
    private final MarketSessionService marketSession;
    private final ExecutorService dailyReader = Executors.newSingleThreadExecutor();
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final Map<Long, Setup> intraday = new HashMap<>();
    private final Map<Long, SessionPrices> seenPrices = new HashMap<>();
    private final Map<Long, DailySetup> swing = new ConcurrentHashMap<>();
    private final Set<String> queued = ConcurrentHashMap.newKeySet();
    private final Map<Long, Setup> leaders = new ConcurrentHashMap<>();
    private volatile Set<Long> monitored = Set.of();
    private volatile OffsetDateTime leadersRetryAt;
    private boolean leadersRequested;
    private LocalDate activeDate;

    public ManualSetupService(JdbcTemplate database, MarketDataProvider marketData, MarketSessionService marketSession) {
        this.database = database;
        this.marketData = marketData;
        this.marketSession = marketSession;
    }

    public void reset() {
        intraday.clear();
        seenPrices.clear();
        monitored = Set.of();
        leaders.clear();
        leadersRequested = false;
    }

    /** Names every stock being monitored, so the opening-volume ranking can compare them. */
    public void monitorStarted(Set<Long> tokens) {
        monitored = Set.copyOf(tokens);
    }

    public void seedSession(long token, List<Candle> candles) {
        if (candles.isEmpty()) return;
        BigDecimal high = candles.stream().map(Candle::high).max(BigDecimal::compareTo).orElseThrow();
        BigDecimal low = candles.stream().map(Candle::low).min(BigDecimal::compareTo).orElseThrow();
        seenPrices.put(token, new SessionPrices(low, high));
    }

    public void onCompleted(long token, List<Candle> history, CandleInterval interval) {
        if (interval != CandleInterval.FIVE_MINUTE) return;
        Setup setup = ManualPullbackRules.evaluate(history, Strategy.INTRADAY_PULLBACK);
        if (setup == null) intraday.remove(token);
        else intraday.put(token, setup);
    }

    /** Turns a confirmed retest into a suggestion with prices. It never reaches order routing. */
    public void onConfirmedRetest(String symbol, LiveMarketTick tick, OpeningRangeRetest.Setup retest, Candle candle) {
        Setup setup = ManualPullbackRules.confirmedRetest(retest.side(), candle.timestamp(), candle.close(),
                retest.level());
        if (setup != null) qualify(symbol, tick, setup, OffsetDateTime.now(INDIA));
    }

    public void onTick(String symbol, LiveMarketTick tick) {
        OffsetDateTime time = tick.timestamp().withOffsetSameInstant(INDIA);
        OffsetDateTime now = OffsetDateTime.now(INDIA);
        if (time.isBefore(now.minusSeconds(30)) || time.isAfter(now.plusSeconds(5))) return;
        LocalDate date = now.toLocalDate();
        if (!date.equals(activeDate)) {
            activeDate = date;
            queued.clear();
            swing.entrySet().removeIf(entry -> !entry.getValue().date().equals(date));
            leaders.clear();
            leadersRequested = false;
        }
        requestLeaders(now);

        long token = tick.instrumentToken();
        BigDecimal traded = tick.price();
        SessionPrices session = seenPrices.merge(token, new SessionPrices(traded, traded),
                (prior, current) -> new SessionPrices(prior.low().min(current.low()), prior.high().max(current.high())));
        Setup setup = intraday.get(token);
        if (setup != null) {
            if (!time.isBefore(setup.candleStart().plusMinutes(10)) || setup.invalidated(tick.price())) {
                intraday.remove(token);
            } else if (!time.isBefore(setup.candleStart().plusMinutes(5)) && marketSession.isNewEntryAllowed(time)) {
                qualify(symbol, tick, setup, now);
            }
        }
        Setup leader = leaders.get(token);
        if (leader != null) {
            if (leader.invalidated(tick.price())) leaders.remove(token);
            else if (marketSession.isNewEntryAllowed(time)) qualify(symbol, tick, leader, now);
        }
        DailySetup daily = swing.get(token);
        if (daily == null || (daily.retryAt() != null && !now.isBefore(daily.retryAt()))) {
            swing.put(token, new DailySetup(date, null, null));
            dailyReader.submit(() -> loadSwing(token, date));
        } else if (daily.setup() != null) {
            if (daily.setup().invalidated(session.low()) || daily.setup().invalidated(session.high())) {
                swing.put(token, new DailySetup(date, null, null));
            }
            else qualify(symbol, tick, daily.setup(), now);
        }
    }

    private void requestLeaders(OffsetDateTime now) {
        boolean retry = leadersRetryAt != null && !now.isBefore(leadersRetryAt);
        if ((leadersRequested && !retry) || now.toLocalTime().isBefore(LEADERS_READY) || monitored.isEmpty()) return;
        leadersRequested = true;
        leadersRetryAt = null;
        Set<Long> tokens = monitored;
        dailyReader.submit(() -> loadLeaders(tokens, now.toLocalDate()));
    }

    private void loadLeaders(Set<Long> tokens, LocalDate date) {
        try {
            Map<Long, List<Candle>> history = new HashMap<>();
            for (long token : tokens) {
                if (tokens != monitored) return;
                history.put(token, marketData.historicalCandles(token, CandleInterval.FIVE_MINUTE,
                        date.minusDays(LEADER_HISTORY_DAYS).atStartOfDay().atOffset(INDIA), OffsetDateTime.now(INDIA)));
            }
            var found = new HashMap<Long, Setup>();
            for (var leader : OpeningVolumeLeaders.rank(history, date, OPEN)) {
                if (stillWaiting(leader.setup(), history.get(leader.token()), date)) {
                    found.put(leader.token(), leader.setup());
                }
            }
            if (tokens == monitored) leaders.putAll(found);
        } catch (RuntimeException error) {
            log.warn("Could not rank opening volume; trying again in a minute", error);
            leadersRetryAt = OffsetDateTime.now(INDIA).plusMinutes(1);
        }
    }

    /** After a mid-session start, drops a breakout that has already happened or failed. */
    private boolean stillWaiting(Setup setup, List<Candle> candles, LocalDate date) {
        return candles.stream()
                .filter(candle -> candle.timestamp().toLocalDate().equals(date)
                        && candle.timestamp().isAfter(setup.candleStart()))
                .noneMatch(candle -> setup.invalidated(candle.low()) || setup.invalidated(candle.high())
                        || (marketSession.isNewEntryAllowed(candle.timestamp())
                                && candle.low().compareTo(setup.entryHigh()) <= 0
                                && candle.high().compareTo(setup.entryLow()) >= 0));
    }

    private void loadSwing(long token, LocalDate date) {
        try {
            LocalDate previous = date.minusDays(1);
            while (!marketSession.isTradingDate(previous)) previous = previous.minusDays(1);
            OffsetDateTime end = date.atStartOfDay().atOffset(INDIA);
            List<Candle> history = marketData.historicalCandles(token, CandleInterval.DAY, end.minusDays(35), end)
                    .stream().filter(candle -> candle.timestamp().withOffsetSameInstant(INDIA).toLocalDate().isBefore(date))
                    .sorted(Comparator.comparing(Candle::timestamp)).toList();
            boolean upToDate = !history.isEmpty()
                    && !history.getLast().timestamp().withOffsetSameInstant(INDIA).toLocalDate().isBefore(previous);
            Setup setup = upToDate ? ManualPullbackRules.evaluate(history, Strategy.SWING_PULLBACK) : null;
            OffsetDateTime retryAt = upToDate ? null : OffsetDateTime.now(INDIA).plusMinutes(5);
            swing.computeIfPresent(token, (ignored, current) -> current.date().equals(date)
                    ? new DailySetup(date, setup, retryAt) : current);
        } catch (RuntimeException error) {
            log.warn("Could not load daily pullback history for instrument {}", token, error);
            swing.computeIfPresent(token, (ignored, current) -> current.date().equals(date)
                    ? new DailySetup(date, null, OffsetDateTime.now(INDIA).plusMinutes(5)) : current);
        }
    }

    private void qualify(String symbol, LiveMarketTick tick, Setup setup, OffsetDateTime now) {
        boolean buy = setup.side() == OrderSide.BUY;
        BigDecimal quote = buy ? tick.ask() : tick.bid();
        BigDecimal reference = quote != null && quote.signum() > 0 ? quote : tick.price();
        if (!setup.contains(reference)) return;
        String key = tick.instrumentToken() + ":" + setup.strategy() + ":" + setup.candleStart();
        if (!queued.add(key)) return;
        writer.submit(() -> {
            try {
                database.update("""
                        INSERT INTO manual_watch_setup (
                            provider, instrument_token, symbol, strategy, timeframe, candle_start, signal_type,
                            qualified_at, reference_price, entry_low, entry_high, stop_loss, target_price, reward_to_risk
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT DO NOTHING
                        """, marketData.providerName(), tick.instrumentToken(), symbol, setup.strategy().name(),
                        setup.strategy().timeframe, setup.candleStart(), buy ? "WATCH_LONG" : "WATCH_SHORT", now,
                        reference, setup.entryLow(), setup.entryHigh(), setup.stop(), setup.target(),
                        setup.rewardToRisk(reference));
            } catch (RuntimeException error) {
                queued.remove(key);
                log.warn("Could not save manual pullback setup for {}", symbol, error);
            }
        });
    }

    public List<WatchAlertView> since(OffsetDateTime cutoff, int limit) {
        return database.query("""
                SELECT * FROM manual_watch_setup
                WHERE provider = ? AND qualified_at >= ?
                ORDER BY qualified_at DESC, instrument_token, strategy
                LIMIT ?
                """, (row, index) -> new WatchAlertView(row.getLong("instrument_token"), row.getString("symbol"),
                row.getString("signal_type"), row.getObject("candle_start", OffsetDateTime.class),
                row.getObject("qualified_at", OffsetDateTime.class), row.getBigDecimal("reference_price"),
                row.getBigDecimal("stop_loss"), row.getString("strategy"), row.getString("timeframe"),
                row.getBigDecimal("entry_low"), row.getBigDecimal("entry_high"), row.getBigDecimal("target_price"),
                row.getBigDecimal("reward_to_risk")), marketData.providerName(), cutoff, limit);
    }

    @PreDestroy
    void shutdown() {
        dailyReader.shutdownNow();
        writer.shutdown();
    }

    private record SessionPrices(BigDecimal low, BigDecimal high) {}

    private record DailySetup(LocalDate date, Setup setup, OffsetDateTime retryAt) {}
}
