package com.dileephl.marketscanner.service.momentum;

import com.dileephl.marketscanner.config.MarketSessionProperties;
import com.dileephl.marketscanner.dto.MomentumPaperView;
import com.dileephl.marketscanner.entity.MarketInstrumentEntity;
import com.dileephl.marketscanner.integration.marketdata.MarketDataProvider;
import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.repository.MarketInstrumentRepository;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.momentum.MomentumPortfolio.Account;
import com.dileephl.marketscanner.service.momentum.MomentumPortfolio.Holding;

import jakarta.annotation.PreDestroy;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Runs the simulated monthly momentum portfolio from completed daily candles. It reads prices and
 * writes its own tables. It has no access to order routing.
 */
@Slf4j
@Service
public class MomentumPaperService {
    static final String BENCHMARK = "NIFTY 50";
    private static final long BENCHMARK_TOKEN = 256265;
    private static final int HISTORY_DAYS = 420;
    private static final int MAX_CONSECUTIVE_FAILURES = 5;
    private static final double MAX_FAILED_SHARE = 0.02;
    private static final int RECENT_TRADES = 60;
    private static final BigDecimal MIN_CAPITAL = new BigDecimal("50000");
    private static final BigDecimal MAX_CAPITAL = new BigDecimal("10000000");
    // Kite shares one historical-data limit, so leave it to the live monitor around market hours.
    private static final int QUIET_MINUTES = 15;
    // Two-character series suffixes cover SME, bond and trade-to-trade listings such as -SM and -BE.
    private static final Pattern OTHER_SERIES = Pattern.compile(".*-[A-Z0-9]{2}");
    private static final Pattern FUND_SYMBOL =
            Pattern.compile(".*(BEES|ETF|LIQUID|GOLD|SILVER|NIFTY|SENSEX).*|.*(CASE|ADD)|MOM.*");
    private static final Pattern FUND_NAME = Pattern.compile(".*(\\bETF\\b|AMC - |MUTUAL FUND).*");

    private final MarketDataProvider marketData;
    private final MarketInstrumentRepository instruments;
    private final MarketSessionService sessions;
    private final MarketSessionProperties hours;
    private final MomentumPaperStore store;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService worker =
            Executors.newSingleThreadExecutor(
                    task -> {
                        Thread thread = new Thread(task, "quantpilot-momentum-paper");
                        thread.setDaemon(true);
                        return thread;
                    });
    private volatile String message;
    private volatile boolean failed;

    @Autowired
    public MomentumPaperService(
            MarketDataProvider marketData,
            MarketInstrumentRepository instruments,
            MarketSessionService sessions,
            MarketSessionProperties hours,
            MomentumPaperStore store) {
        this(
                marketData,
                instruments,
                sessions,
                hours,
                store,
                Clock.system(ZoneId.of(hours.getZoneId())));
    }

    MomentumPaperService(
            MarketDataProvider marketData,
            MarketInstrumentRepository instruments,
            MarketSessionService sessions,
            MarketSessionProperties hours,
            MomentumPaperStore store,
            Clock clock) {
        this.marketData = marketData;
        this.instruments = instruments;
        this.sessions = sessions;
        this.hours = hours;
        this.store = store;
        this.clock = clock;
    }

    /** Creates the portfolio, or resumes a paused one with its history and capital unchanged. */
    public MomentumPaperView start(BigDecimal capital) {
        if (store.account().isPresent()) {
            store.setEnabled(true);
        } else {
            if (capital == null
                    || capital.compareTo(MIN_CAPITAL) < 0
                    || capital.compareTo(MAX_CAPITAL) > 0) {
                throw new IllegalArgumentException(
                        "Starting capital must be between ₹50,000 and ₹1,00,00,000");
            }
            store.create(capital.setScale(2, RoundingMode.DOWN), LocalDate.now(clock));
        }
        submitUpdate();
        return view();
    }

    public MomentumPaperView pause() {
        store.setEnabled(false);
        return view();
    }

    @Scheduled(fixedDelay = 900_000L, initialDelay = 90_000L)
    void scheduledUpdate() {
        submitUpdate();
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }

    private void submitUpdate() {
        if (!running.compareAndSet(false, true)) return;
        worker.submit(
                () -> {
                    try {
                        update();
                        failed = false;
                    } catch (RuntimeException error) {
                        failed = true;
                        message = error.getMessage();
                        log.warn("Momentum paper update did not complete: {}", error.getMessage());
                    } finally {
                        running.set(false);
                    }
                });
    }

    void update() {
        Account account = store.account().filter(Account::enabled).orElse(null);
        if (account == null) {
            message = null;
            return;
        }
        LocalDate previous =
                account.lastSession() == null ? account.startedOn() : account.lastSession();
        if (!previous.isBefore(latestCompletedSession())) {
            message = null;
            return;
        }
        if (nearMarketHours()) {
            message = "Waiting for the market to close before loading prices.";
            return;
        }

        List<Candle> benchmark = daily(benchmarkToken(), previous.minusDays(HISTORY_DAYS));
        DailyPrices prices =
                new DailyPrices(
                        benchmark.stream()
                                .map(candle -> candle.timestamp().toLocalDate())
                                .distinct()
                                .sorted()
                                .toList());
        List<LocalDate> pending =
                prices.sessions().stream().filter(date -> date.isAfter(previous)).toList();
        if (pending.isEmpty()) {
            message = null;
            return;
        }
        var benchmarkPrices = new DailyPrices(prices.sessions());
        benchmarkPrices.add(BENCHMARK, benchmark);

        List<Holding> held = store.holdings();
        loadPrices(
                prices,
                held.stream().map(Holding::symbol).collect(Collectors.toSet()),
                MomentumPortfolio.reviewDue(account, pending.size()),
                previous.minusDays(HISTORY_DAYS));

        var portfolio = new MomentumPortfolio(account, held);
        portfolio.applySplits(prices);
        for (LocalDate session : pending) {
            portfolio.advance(
                    prices, benchmarkPrices.series(BENCHMARK), prices.indexOf(session));
        }
        store.save(portfolio, account);
        message = null;
    }

    private void loadPrices(
            DailyPrices prices, Set<String> held, boolean review, LocalDate from) {
        Map<String, Long> tokens = new TreeMap<>();
        for (MarketInstrumentEntity item :
                instruments.findByProviderAndExchangeOrderByTradingsymbolAsc(
                        marketData.providerName(), "NSE")) {
            if (held.contains(item.getTradingsymbol()) || (review && isStock(item))) {
                tokens.put(item.getTradingsymbol(), item.getInstrumentToken());
            }
        }
        if (review && tokens.size() <= held.size()) {
            throw new IllegalStateException("Sync NSE instruments before the first review");
        }
        int done = 0;
        int failures = 0;
        int consecutive = 0;
        for (var entry : tokens.entrySet()) {
            if (Thread.currentThread().isInterrupted()) {
                throw new IllegalStateException("The momentum update was interrupted");
            }
            if (review && nearMarketHours()) {
                throw new IllegalStateException(
                        "Loading prices ran into market hours; it will start again after the close");
            }
            message = "Loading daily prices: " + ++done + " of " + tokens.size();
            try {
                prices.add(entry.getKey(), daily(entry.getValue(), from));
                consecutive = 0;
            } catch (RuntimeException error) {
                failures++;
                // Without a holding's price the portfolio value would be wrong, so do not save.
                if (held.contains(entry.getKey()) || ++consecutive >= MAX_CONSECUTIVE_FAILURES) {
                    throw error;
                }
            }
        }
        if (failures > tokens.size() * MAX_FAILED_SHARE) {
            throw new IllegalStateException(
                    "Prices were missing for " + failures + " of " + tokens.size() + " stocks");
        }
    }

    private List<Candle> daily(long token, LocalDate from) {
        var zone = clock.getZone();
        return marketData.historicalCandles(
                token,
                CandleInterval.DAY,
                from.atStartOfDay(zone).toOffsetDateTime(),
                ZonedDateTime.now(clock).toOffsetDateTime());
    }

    private long benchmarkToken() {
        return instruments
                .findByProviderAndExchangeAndTradingsymbolIn(
                        marketData.providerName(), "NSE", List.of(BENCHMARK))
                .stream()
                .findFirst()
                .map(MarketInstrumentEntity::getInstrumentToken)
                .orElse(BENCHMARK_TOKEN);
    }

    static boolean isStock(MarketInstrumentEntity item) {
        String name = item.getInstrumentName();
        return "NSE".equals(item.getSegment())
                && "EQ".equals(item.getInstrumentType())
                && name != null
                && !name.isBlank()
                && !OTHER_SERIES.matcher(item.getTradingsymbol()).matches()
                && !FUND_SYMBOL.matcher(item.getTradingsymbol()).matches()
                && !FUND_NAME.matcher(name.toUpperCase(Locale.ROOT)).matches();
    }

    /** The provider releases a day's candle after midnight, so today never counts. */
    private LocalDate latestCompletedSession() {
        LocalDate date = LocalDate.now(clock).minusDays(1);
        while (!sessions.isTradingDate(date)) date = date.minusDays(1);
        return date;
    }

    private boolean nearMarketHours() {
        ZonedDateTime now = ZonedDateTime.now(clock);
        LocalTime time = now.toLocalTime();
        return sessions.isTradingDate(now.toLocalDate())
                && !time.isBefore(hours.getOpen().minusMinutes(QUIET_MINUTES))
                && time.isBefore(hours.getClose().plusMinutes(QUIET_MINUTES));
    }

    public MomentumPaperView view() {
        Account account = store.account().orElse(null);
        if (account == null) return MomentumPaperView.notStarted();
        var values = store.values();
        var latest = values.isEmpty() ? null : values.getLast();
        BigDecimal peak = account.startingCapital();
        BigDecimal deepest = BigDecimal.ZERO;
        for (var value : values) {
            peak = peak.max(value.portfolio());
            deepest = deepest.min(change(value.portfolio(), peak));
        }
        return new MomentumPaperView(
                !account.enabled() ? "PAUSED" : running.get() ? "UPDATING" : "RUNNING",
                failed,
                message,
                account.startedOn(),
                account.lastSession(),
                account.lastReview(),
                account.lastReview() == null
                        ? 1
                        : MomentumPortfolio.REVIEW_EVERY - account.sessionsSinceReview(),
                account.startingCapital(),
                account.cash(),
                latest == null ? account.startingCapital() : latest.portfolio(),
                latest == null ? account.startingCapital() : latest.benchmark(),
                latest == null
                        ? BigDecimal.ZERO
                        : change(latest.portfolio(), account.startingCapital()),
                latest == null
                        ? BigDecimal.ZERO
                        : change(latest.benchmark(), account.startingCapital()),
                deepest,
                store.totalCharges(),
                store.holdings().stream()
                        .map(
                                holding ->
                                        new MomentumPaperView.HoldingView(
                                                holding.symbol(),
                                                holding.quantity(),
                                                holding.boughtOn(),
                                                holding.cost(),
                                                holding.lastPrice(),
                                                holding.lastPriceOn(),
                                                holding.value(),
                                                holding.value().subtract(holding.cost())))
                        .toList(),
                store.recentTrades(RECENT_TRADES).stream()
                        .map(
                                trade ->
                                        new MomentumPaperView.TradeView(
                                                trade.date(),
                                                trade.symbol(),
                                                trade.side(),
                                                trade.quantity(),
                                                trade.price(),
                                                trade.charges(),
                                                trade.realisedPnl()))
                        .toList(),
                values.stream()
                        .map(
                                value ->
                                        new MomentumPaperView.ValueView(
                                                value.date(), value.portfolio(), value.benchmark()))
                        .toList());
    }

    private static BigDecimal change(BigDecimal value, BigDecimal from) {
        return value.subtract(from)
                .multiply(BigDecimal.valueOf(100))
                .divide(from, 2, RoundingMode.HALF_UP);
    }
}
