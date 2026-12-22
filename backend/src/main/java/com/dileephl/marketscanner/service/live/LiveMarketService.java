package com.dileephl.marketscanner.service.live;

import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.config.ScannerProperties;
import com.dileephl.marketscanner.dto.LiveCandleView;
import com.dileephl.marketscanner.dto.LiveFeedStatus;
import com.dileephl.marketscanner.dto.LiveSignalView;
import com.dileephl.marketscanner.dto.LiveWatchlistView;
import com.dileephl.marketscanner.dto.PagedResponse;
import com.dileephl.marketscanner.dto.SignalVerificationView;
import com.dileephl.marketscanner.dto.WatchAlertView;
import com.dileephl.marketscanner.dto.StrategyResearchView.PaperStatus;
import com.dileephl.marketscanner.entity.LiveCandleEntity;
import com.dileephl.marketscanner.entity.LiveSignalEntity;
import com.dileephl.marketscanner.entity.MarketInstrumentEntity;
import com.dileephl.marketscanner.entity.WatchlistEntryEntity;
import com.dileephl.marketscanner.ingestion.FiveMinuteCandleAggregator;
import com.dileephl.marketscanner.ingestion.MarketTick;
import com.dileephl.marketscanner.integration.marketdata.LiveMarketDataFeed;
import com.dileephl.marketscanner.integration.marketdata.MarketDataProvider;
import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.model.LiveMarketTick;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.repository.LiveCandleRepository;
import com.dileephl.marketscanner.repository.LiveSignalRepository;
import com.dileephl.marketscanner.repository.MarketInstrumentRepository;
import com.dileephl.marketscanner.repository.WatchlistEntryRepository;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.SignalEngine;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.SignalEngine.TradeSignal;
import com.dileephl.marketscanner.service.execution.AutomatedExecutionService;
import com.dileephl.marketscanner.service.strategy.OpeningRangeRetest;
import com.dileephl.marketscanner.service.strategy.StrategyPaperService;
import com.dileephl.marketscanner.util.TradingHistoryWindow;

import jakarta.annotation.PreDestroy;

import lombok.extern.slf4j.Slf4j;

import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Slf4j
@Service
public class LiveMarketService {
    private static final List<String> ACTIONABLE_EVALUATIONS = List.of("WATCH_LONG", "WATCH_SHORT");
    private static final ZoneOffset INDIA_OFFSET = ZoneOffset.ofHoursMinutes(5, 30);
    private static final int MAX_PAGE_SIZE = 50;

    private final LiveMarketDataFeed liveFeed;
    private final MarketDataProvider marketDataProvider;
    private final MarketInstrumentRepository instrumentRepository;
    private final WatchlistEntryRepository watchlistRepository;
    private final LiveSignalRepository signalRepository;
    private final LiveCandleRepository candleRepository;
    private final MarketSessionService marketSessionService;
    private final SignalEngine signalEngine;
    private FiveMinuteCandleAggregator aggregator;
    private CandleInterval activeInterval;
    private final ScannerProperties scannerProperties;
    private ScannerProperties.Settings retestSettings;
    private final AutomatedExecutionService automatedExecution;
    private final SignalVerificationService verificationService;
    private final KiteConnectProperties kiteProperties;
    private final StrategyPaperService paper;
    private final ManualSetupService manualSetups;
    private final OpeningRangeRetest retests = new OpeningRangeRetest();
    private final Map<Long, String> symbolsByToken = new HashMap<>();
    private final Map<String, List<Candle>> candlesBySymbol = new HashMap<>();
    private final Map<String, OffsetDateTime> partialBuckets = new HashMap<>();
    private final Map<Long, List<Candle>> startupHistory = new HashMap<>();
    private OffsetDateTime startupHistoryCutoff;
    private CandleInterval startupHistoryInterval;
    private volatile LocalDate manualStopDate;
    private long subscription;
    private final ExecutorService executionExecutor =
            Executors.newSingleThreadExecutor(
                    task -> {
                        Thread thread = new Thread(task, "quantpilot-live-execution");
                        thread.setDaemon(true);
                        return thread;
                    });
    private final ExecutorService candleRepairs =
            Executors.newSingleThreadExecutor(
                    task -> {
                        Thread thread = new Thread(task, "quantpilot-candle-repair");
                        thread.setDaemon(true);
                        return thread;
                    });

    public LiveMarketService(
            LiveMarketDataFeed liveFeed,
            MarketDataProvider marketDataProvider,
            MarketInstrumentRepository instrumentRepository,
            WatchlistEntryRepository watchlistRepository,
            LiveSignalRepository signalRepository,
            LiveCandleRepository candleRepository,
            MarketSessionService marketSessionService,
            SignalEngine signalEngine,
            ScannerProperties scannerProperties,
            AutomatedExecutionService automatedExecution,
            SignalVerificationService verificationService,
            KiteConnectProperties kiteProperties,
            StrategyPaperService paper,
            ManualSetupService manualSetups) {
        this.liveFeed = liveFeed;
        this.marketDataProvider = marketDataProvider;
        this.instrumentRepository = instrumentRepository;
        this.watchlistRepository = watchlistRepository;
        this.signalRepository = signalRepository;
        this.candleRepository = candleRepository;
        this.marketSessionService = marketSessionService;
        this.signalEngine = signalEngine;
        this.scannerProperties = scannerProperties;
        this.automatedExecution = automatedExecution;
        this.verificationService = verificationService;
        this.kiteProperties = kiteProperties;
        this.paper = paper;
        this.manualSetups = manualSetups;
        this.activeInterval = scannerProperties.getCandleInterval();
        this.aggregator = new FiveMinuteCandleAggregator(activeInterval.candleDuration());
    }

    @Transactional
    public LiveWatchlistView addToWatchlist(long instrumentToken) {
        if (!marketSessionService.isOpenNow()) {
            throw new IllegalStateException("Session symbols can be added during NSE market hours");
        }
        String provider = liveFeed.providerName();
        watchlistRepository.lockProvider(provider);
        expirePreviousDayUserEntries(provider);
        WatchlistEntryEntity entry = watchlistEntry(provider, instrumentToken);
        if (!entry.isEnabled()) assertCapacityForNewEntry(provider);
        entry.enable();
        return LiveWatchlistView.from(watchlistRepository.save(entry));
    }

    @Transactional(readOnly = true)
    public List<LiveWatchlistView> defaultWatchlist() {
        return savedDefaults(liveFeed.providerName()).stream()
                .map(LiveWatchlistView::from)
                .toList();
    }

    @Transactional
    public LiveWatchlistView saveDefaultSymbol(long instrumentToken) {
        String provider = liveFeed.providerName();
        watchlistRepository.lockProvider(provider);
        WatchlistEntryEntity entry = watchlistEntry(provider, instrumentToken);
        if (!entry.isAutoManaged()
                && savedDefaults(provider).size() >= kiteProperties.getMaxLiveInstruments()) {
            throw new IllegalStateException(
                    "The default list is limited to "
                            + kiteProperties.getMaxLiveInstruments()
                            + " symbols");
        }
        entry.markAutoManaged();
        watchlistRepository.save(entry);
        prepareDefaultWatchlist(provider);
        return LiveWatchlistView.from(entry);
    }

    @Transactional
    public void removeDefaultSymbol(long instrumentToken) {
        String provider = liveFeed.providerName();
        watchlistRepository.lockProvider(provider);
        watchlistRepository
                .findByProviderAndInstrumentToken(provider, instrumentToken)
                .filter(WatchlistEntryEntity::isAutoManaged)
                .ifPresent(
                        entry -> {
                            entry.markUserManaged();
                            entry.disable();
                            watchlistRepository.save(entry);
                        });
        prepareDefaultWatchlist(provider);
    }

    /** Activates only saved defaults and keeps extra symbols selected for this trading day. */
    @Transactional
    public List<LiveWatchlistView> prepareDefaultWatchlist() {
        String provider = liveFeed.providerName();
        watchlistRepository.lockProvider(provider);
        prepareDefaultWatchlist(provider);
        return watchlist();
    }

    private void prepareDefaultWatchlist(String provider) {
        if (!marketSessionService.isOpenNow()) return;
        expirePreviousDayUserEntries(provider);
        int active = currentSessionEntries().size();
        for (WatchlistEntryEntity entry : savedDefaults(provider)) {
            if (entry.isEnabled()) continue;
            if (active >= kiteProperties.getMaxLiveInstruments()) break;
            entry.enable();
            watchlistRepository.save(entry);
            active++;
        }
    }

    @Transactional
    public void removeFromWatchlist(long instrumentToken) {
        String provider = liveFeed.providerName();
        watchlistRepository.lockProvider(provider);
        WatchlistEntryEntity entry =
                watchlistRepository
                        .findByProviderAndInstrumentToken(provider, instrumentToken)
                        .orElseThrow(
                                () ->
                                        new IllegalArgumentException(
                                                "Symbol is not present in the watchlist"));
        if (entry.isAutoManaged()) {
            throw new IllegalArgumentException(
                    "Remove saved symbols from the default monitoring list");
        }
        entry.disable();
        watchlistRepository.save(entry);
        prepareDefaultWatchlist(provider);
    }

    private List<WatchlistEntryEntity> savedDefaults(String provider) {
        return watchlistRepository.findByProviderAndAutoManagedTrueOrderBySymbolAsc(provider);
    }

    private WatchlistEntryEntity watchlistEntry(String provider, long instrumentToken) {
        MarketInstrumentEntity instrument =
                instrumentRepository
                        .findByProviderAndInstrumentToken(provider, instrumentToken)
                        .orElseThrow(
                                () ->
                                        new IllegalArgumentException(
                                                "Select a symbol from the synced NSE instrument"
                                                    + " list"));
        return watchlistRepository
                .findByProviderAndInstrumentToken(provider, instrumentToken)
                .orElseGet(
                        () -> {
                            var entry =
                                    new WatchlistEntryEntity(
                                            provider,
                                            instrumentToken,
                                            instrument.getTradingsymbol());
                            entry.disable();
                            return entry;
                        });
    }

    @Transactional(readOnly = true)
    public List<LiveWatchlistView> watchlist() {
        if (!marketSessionService.isOpenNow()) return List.of();
        return currentSessionEntries().stream().map(LiveWatchlistView::from).toList();
    }

    private List<WatchlistEntryEntity> currentSessionEntries() {
        // Active watchlist entries expire at the end of the session.
        return watchlistRepository.findByProviderAndEnabledTrueOrderBySymbolAsc(
                liveFeed.providerName());
    }

    @Scheduled(fixedDelay = 30000)
    @Transactional
    public synchronized void stopAfterSession() {
        if (!marketSessionService.isOpenNow()) endSession();
    }

    public synchronized LiveFeedStatus start() {
        manualStopDate = null;
        return startInternal();
    }

    /** Called by the server-side supervisor; browser authentication is not involved. */
    public synchronized LiveFeedStatus startAutomatically() {
        if (manualStopDate != null && manualStopDate.equals(today())) return liveFeed.status();
        return startInternal();
    }

    /** A manual stop suppresses same-day automatic restarts, but not the next session. */
    public synchronized LiveFeedStatus stop() {
        manualStopDate = today();
        stopFeed();
        return liveFeed.status();
    }

    /** Used for session close or a missing/expired Kite token. */
    public synchronized void stopForSessionBoundary() {
        stopFeed();
    }

    /** Ends the trading session and expires every active watchlist row. */
    @Transactional
    public synchronized int endSession() {
        stopFeed();
        String provider = liveFeed.providerName();
        watchlistRepository.lockProvider(provider);
        int disabled = 0;
        for (WatchlistEntryEntity entry :
                watchlistRepository.findByProviderAndEnabledTrueOrderBySymbolAsc(provider)) {
            entry.disable();
            watchlistRepository.save(entry);
            disabled++;
        }
        return disabled;
    }

    private void expirePreviousDayUserEntries(String provider) {
        OffsetDateTime startOfToday = today().atStartOfDay().atOffset(INDIA_OFFSET);
        for (WatchlistEntryEntity entry :
                watchlistRepository.findByProviderAndEnabledTrueAndAutoManagedFalseAndAddedAtBefore(
                        provider, startOfToday)) {
            entry.disable();
            watchlistRepository.save(entry);
        }
    }

    private void assertCapacityForNewEntry(String provider) {
        long enabled =
                watchlistRepository.findByProviderAndEnabledTrueOrderBySymbolAsc(provider).size();
        int capacity = kiteProperties.getMaxLiveInstruments();
        if (enabled >= capacity) {
            throw new IllegalStateException(
                    "The live watchlist is full (maximum " + capacity + " symbols)");
        }
    }

    private synchronized LiveFeedStatus startInternal() {
        if (!marketSessionService.isOpenNow()) {
            throw new IllegalStateException(
                    "Live monitoring is available only during the NSE cash session: "
                            + marketSessionService.status().reason());
        }
        String state = liveFeed.status().state();
        if (!"STOPPED".equalsIgnoreCase(state)) return liveFeed.status();
        List<WatchlistEntryEntity> entries = currentSessionEntries();
        if (entries.isEmpty())
            throw new IllegalStateException(
                    "Add at least one synced symbol to the live watchlist first");
        OffsetDateTime now = OffsetDateTime.now(INDIA_OFFSET);
        OffsetDateTime sessionStart =
                now.toLocalDate().atTime(LocalTime.of(9, 15)).atOffset(INDIA_OFFSET);
        var settings = scannerProperties.settings();
        CandleInterval interval = settings.candleInterval();
        long elapsed = Duration.between(sessionStart, now).toSeconds();
        long intervalSeconds = interval.candleDuration().toSeconds();
        OffsetDateTime cutoff =
                sessionStart.plusSeconds(elapsed / intervalSeconds * intervalSeconds);
        if (!cutoff.equals(startupHistoryCutoff) || interval != startupHistoryInterval) {
            clearStartupHistory();
            startupHistoryCutoff = cutoff;
            startupHistoryInterval = interval;
        }

        for (WatchlistEntryEntity entry : entries) {
            startupHistory.computeIfAbsent(
                    entry.getInstrumentToken(),
                    token ->
                            marketDataProvider
                                    .historicalCandles(token, interval, sessionStart, now)
                                    .stream()
                                    .filter(
                                            candle ->
                                                    !candle.timestamp()
                                                            .plus(interval.candleDuration())
                                                            .isAfter(cutoff))
                                    .sorted(Comparator.comparing(Candle::timestamp))
                                    .toList());
        }
        if (!marketSessionService.isOpenNow()) {
            clearStartupHistory();
            throw new IllegalStateException("NSE cash session closed during monitor startup");
        }

        subscription++;
        activeInterval = interval;
        aggregator = new FiveMinuteCandleAggregator(activeInterval.candleDuration());
        symbolsByToken.clear();
        candlesBySymbol.clear();
        retests.reset();
        retestSettings = settings;
        partialBuckets.clear();
        manualSetups.reset();
        for (WatchlistEntryEntity entry : entries) {
            long token = entry.getInstrumentToken();
            String symbol = entry.getSymbol();
            List<Candle> history = new ArrayList<>(startupHistory.get(token));
            symbolsByToken.put(token, symbol);
            candlesBySymbol.put(symbol, history);
            manualSetups.seedSession(token, history);
            retests.restore(
                    symbol,
                    history,
                    sessionStart,
                    interval.candleDuration(),
                    settings,
                    signalEngine);
        }
        Set<Long> tokens = Set.copyOf(symbolsByToken.keySet());
        liveFeed.start(tokens, this::acceptTick);
        clearStartupHistory();
        if (paper.enabled()) {
            try {
                paper.monitorStarted(candlesBySymbol);
            } catch (RuntimeException error) {
                log.warn("Unable to seed strategy paper session", error);
                paper.stop();
            }
        }
        return liveFeed.status();
    }

    private void clearStartupHistory() {
        startupHistory.clear();
        startupHistoryCutoff = null;
        startupHistoryInterval = null;
    }

    private void stopFeed() {
        subscription++;
        clearStartupHistory();
        liveFeed.stop();
        symbolsByToken.clear();
        candlesBySymbol.clear();
        retests.reset();
        partialBuckets.clear();
        aggregator.reset();
        manualSetups.reset();
    }

    private LocalDate today() {
        return OffsetDateTime.now(INDIA_OFFSET).toLocalDate();
    }

    @PreDestroy
    void shutdownExecutionExecutor() {
        executionExecutor.shutdownNow();
        candleRepairs.shutdownNow();
    }

    public PaperStatus startStrategyPaper() {
        Map<String, List<Candle>> seeds = new HashMap<>();
        synchronized (this) {
            if (symbolsByToken.isEmpty())
                throw new IllegalStateException("Start Live Monitor before paper comparison");
            candlesBySymbol.forEach((symbol, bars) -> seeds.put(symbol, List.copyOf(bars)));
        }
        return paper.start(seeds);
    }

    public boolean isManuallyStoppedToday() {
        return today().equals(manualStopDate);
    }

    public LiveFeedStatus status() {
        return liveFeed.status();
    }

    @Transactional(readOnly = true)
    public List<LiveSignalView> recentSignals() {
        return recentSignals(null, null, 25);
    }

    @Transactional(readOnly = true)
    public List<LiveSignalView> recentSignals(String symbol, String type, int limit) {
        String symbolFilter = symbol == null ? "" : symbol.trim();
        String typeFilter = type == null ? "" : type.trim();
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return currentSignalsPage(symbolFilter, typeFilter, 0, safeLimit).items();
    }

    @Transactional(readOnly = true)
    public List<WatchAlertView> recentWatchAlerts() {
        OffsetDateTime cutoff = OffsetDateTime.now(INDIA_OFFSET).minusMinutes(2);
        var rows = new ArrayList<>(manualSetups.since(cutoff, Integer.MAX_VALUE));
        signalRepository.findByGeneratedAtAfterOrderByGeneratedAtDesc(cutoff).stream()
                .filter(signal -> ACTIONABLE_EVALUATIONS.contains(signal.getSignalType()))
                .map(signal -> WatchAlertView.scanner(LiveSignalView.from(signal)))
                .forEach(rows::add);
        rows.sort(Comparator.comparing(WatchAlertView::generatedAt).reversed());
        return rows;
    }

    @Transactional(readOnly = true)
    public List<WatchAlertView> recentManualSetups() {
        return manualSetups.since(today().atStartOfDay().atOffset(INDIA_OFFSET), 50);
    }

    @Transactional(readOnly = true)
    public List<LiveCandleView> recentCandles() {
        return currentCandlesPage(0, 100).items();
    }

    @Transactional(readOnly = true)
    public PagedResponse<LiveSignalView> currentSignalsPage(
            String symbol, String type, int page, int pageSize) {
        int safePage = Math.max(0, page);
        int safePageSize = Math.max(1, Math.min(pageSize, MAX_PAGE_SIZE));
        String symbolFilter = symbol == null ? "" : symbol.trim();
        String typeFilter = type == null ? "" : type.trim();
        return PagedResponse.from(
                signalRepository.findSince(
                        sessionStart(),
                        symbolFilter,
                        typeFilter,
                        PageRequest.of(safePage, safePageSize)),
                LiveSignalView::from);
    }

    @Transactional(readOnly = true)
    public PagedResponse<LiveCandleView> currentCandlesPage(int page, int pageSize) {
        return candlesPage(page, pageSize, null, null, null);
    }

    public PagedResponse<LiveCandleView> candlesPage(
            int page, int pageSize, String symbol, OffsetDateTime candleStart, LocalDate date) {
        int safePage = Math.max(0, page);
        int safePageSize = Math.max(1, Math.min(pageSize, MAX_PAGE_SIZE));
        var request = PageRequest.of(safePage, safePageSize);
        if (candleStart != null && !TradingHistoryWindow.of(date, 7).contains(candleStart)) {
            throw new IllegalArgumentException("Candle is outside the selected history window");
        }
        var window = TradingHistoryWindow.of(date, 1);
        var candles =
                symbol != null && candleStart != null
                        ? candleRepository.findBySymbolAndCandleStartOrderByGeneratedAtDesc(
                                symbol, candleStart, request)
                        : candleRepository
                                .findByCandleStartGreaterThanEqualAndCandleStartLessThanOrderByCandleStartDesc(
                                        window.start(), window.end(), request);
        return PagedResponse.from(candles, LiveCandleView::from);
    }

    @Transactional(readOnly = true)
    public PagedResponse<SignalVerificationView> verificationPage(
            int days, int page, int pageSize, LocalDate date) {
        return verificationService.page(days, page, pageSize, date);
    }

    @Transactional(readOnly = true)
    public List<LiveSignalView> historySignals(int days) {
        int safeDays = Math.max(1, Math.min(days, 7));
        OffsetDateTime cutoff = OffsetDateTime.now(INDIA_OFFSET).minusDays(safeDays);
        return signalRepository.findByGeneratedAtAfterOrderByGeneratedAtDesc(cutoff).stream()
                .map(LiveSignalView::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<LiveCandleView> historyCandles(int days) {
        int safeDays = Math.max(1, Math.min(days, 7));
        OffsetDateTime cutoff = OffsetDateTime.now(INDIA_OFFSET).minusDays(safeDays);
        return candleRepository
                .findByGeneratedAtAfterAndEvaluationTypeInOrderByGeneratedAtDesc(
                        cutoff, ACTIONABLE_EVALUATIONS)
                .stream()
                .map(LiveCandleView::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public MonitorHistoryPage historyPage(int days, int page, int pageSize, LocalDate date) {
        int safeDays = Math.max(1, Math.min(days, 7));
        int safePageSize = Math.max(1, Math.min(pageSize, MAX_PAGE_SIZE));
        var window = TradingHistoryWindow.of(date, safeDays);
        return new MonitorHistoryPage(
                safeDays,
                PagedResponse.from(
                        candleRepository
                                .findByCandleStartGreaterThanEqualAndCandleStartLessThanAndEvaluationTypeInOrderByCandleStartDescIdAsc(
                                        window.start(),
                                        window.end(),
                                        ACTIONABLE_EVALUATIONS,
                                        PageRequest.of(Math.max(0, page), safePageSize)),
                        LiveCandleView::from));
    }

    private OffsetDateTime sessionStart() {
        return OffsetDateTime.now(INDIA_OFFSET)
                .toLocalDate()
                .atTime(LocalTime.of(9, 15))
                .atOffset(INDIA_OFFSET);
    }

    public record MonitorHistoryPage(int days, PagedResponse<LiveCandleView> watchSetups) {}

    private synchronized void acceptTick(LiveMarketTick tick) {
        if (!marketSessionService.isOpen(tick.timestamp())) return;
        String symbol = symbolsByToken.get(tick.instrumentToken());
        if (symbol == null) return;
        if (tick.volumeBaseline()) {
            aggregator.discard(symbol);
            partialBuckets.put(symbol, aggregator.bucketStart(tick.timestamp()));
        }
        if (tick.quantity() > 0) {
            aggregator
                    .acceptVolumeDelta(
                            new MarketTick(symbol, tick.timestamp(), tick.price(), tick.quantity()))
                    .ifPresent(candle -> onCompletedCandle(tick, symbol, candle));
            OffsetDateTime uncovered = partialBuckets.get(symbol);
            if (uncovered != null && aggregator.bucketStart(tick.timestamp()).isAfter(uncovered)) {
                partialBuckets.remove(symbol);
                repairCandle(tick.instrumentToken(), symbol, uncovered, subscription);
            }
        }
        manualSetups.onTick(symbol, tick);
        if (paper.enabled()) {
            try {
                paper.quote(symbol, tick);
            } catch (RuntimeException error) {
                log.warn("Unable to process strategy paper quote", error);
                paper.stop();
            }
        }
    }

    private void onCompletedCandle(LiveMarketTick completionTick, String symbol, Candle candle) {
        long instrumentToken = completionTick.instrumentToken();
        List<Candle> history =
                candlesBySymbol.computeIfAbsent(symbol, ignored -> new ArrayList<>());
        if (candle.timestamp().equals(partialBuckets.get(symbol))) {
            partialBuckets.remove(symbol);
            if (!candleRepository.existsByProviderAndInstrumentTokenAndCandleStart(
                    liveFeed.providerName(), instrumentToken, candle.timestamp())) {
                candleRepository.save(
                        new LiveCandleEntity(
                                liveFeed.providerName(),
                                instrumentToken,
                                symbol,
                                candle,
                                "INCOMPLETE_DATA",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                "Volume baseline was established partway through this candle"));
            }
            repairCandle(instrumentToken, symbol, candle.timestamp(), subscription);
            return;
        }
        if (history.stream().anyMatch(existing -> existing.timestamp().isEqual(candle.timestamp())))
            return;
        history.add(candle);
        manualSetups.onCompleted(instrumentToken, history, activeInterval);
        if (paper.enabled()) paper.addBar(symbol, candle);
        if (candleRepository.existsByProviderAndInstrumentTokenAndCandleStart(
                liveFeed.providerName(), instrumentToken, candle.timestamp())) return;
        var settings = currentRetestSettings();
        TradeSignal scan =
                settings.enabled() && history.size() >= settings.minimumCandles()
                        ? signalEngine.evaluate(symbol, List.copyOf(history), settings)
                        : null;
        var retest =
                scan == null
                        ? null
                        : retests.evaluate(
                                history,
                                scan,
                                sessionStart(),
                                settings.openingRangeCandles(),
                                activeInterval.candleDuration());
        boolean confirmed = retest != null && retest.stage() == OpeningRangeRetest.Stage.CONFIRMED;
        boolean entryAllowed = confirmed
                && retest.holdsAt(completionTick.price())
                && !retest.exceedsEntryCap(completionTick.price());
        TradeSignal signal = confirmed ? retest.confirmedSignal(scan) : scan;
        String entryBlock =
                entryAllowed || retest == null
                        ? ""
                        : confirmed
                                ? retestPriceBlock(retest, completionTick.price())
                                : describeRetest(
                                        retest, history.get(history.size() - 2), candle, scan);
        String evaluationType =
                !settings.enabled()
                        ? "NO_TRADE"
                        : signal == null ? "WARMING_UP" : signal.type().name();
        String scanReasons =
                !settings.enabled()
                        ? "Scanner strategy is disabled"
                        : signal == null
                                ? "Waiting for " + settings.minimumCandles() + " completed candles"
                                : String.join(" · ", signal.reasons());
        String reasons =
                entryBlock.isEmpty()
                                || (signal.type() == SignalEngine.SignalType.NO_TRADE
                                        && retest.stage()
                                                == OpeningRangeRetest.Stage.NO_FRESH_BREAKOUT)
                        ? scanReasons
                        : scanReasons + " · " + entryBlock;
        candleRepository.save(
                new LiveCandleEntity(
                        liveFeed.providerName(),
                        instrumentToken,
                        symbol,
                        candle,
                        evaluationType,
                        signal == null ? null : signal.referencePrice(),
                        signal == null ? null : signal.vwap(),
                        signal == null ? null : signal.invalidationReference(),
                        signal == null ? null : signal.openingRangeHigh(),
                        signal == null ? null : signal.openingRangeLow(),
                        signal == null ? null : signal.averageVolume(),
                        signal == null ? null : signal.volumeThreshold(),
                        reasons));
        String provider = liveFeed.providerName();
        boolean actionable = signal != null && signal.type() != SignalEngine.SignalType.NO_TRADE;
        boolean retestEnded = unconfirmedRetestEnded(retest);
        if (actionable) {
            if (signalRepository.existsByProviderAndInstrumentTokenAndCandleStart(
                    provider, instrumentToken, candle.timestamp())) return;
            signalRepository.save(
                    new LiveSignalEntity(
                            provider,
                            instrumentToken,
                            symbol,
                            candle.timestamp(),
                            signal.type().name(),
                            signal.referencePrice(),
                            signal.vwap(),
                            signal.invalidationReference(),
                            signal.openingRangeHigh(),
                            signal.openingRangeLow(),
                            signal.averageVolume(),
                            signal.volumeThreshold(),
                            reasons));
        }
        if (entryAllowed) {
            CandleInterval interval = activeInterval;
            long generation = subscription;
            executionExecutor.submit(
                    () -> {
                        if (!isCurrentSubscription(generation)) return;
                        automatedExecution.onConfirmedRetest(
                                provider, instrumentToken, symbol, candle, signal, interval);
                    });
        } else if (actionable || retestEnded) {
            TradeSignal reviewed =
                    retestEnded ? retest.signalForSetup(scan, List.of(entryBlock)) : signal;
            String decision = retestDecision(retest.stage());
            String analysis = retestAnalysis(history, reviewed, retest, decision, entryBlock);
            executionExecutor.submit(
                    () ->
                            verificationService.record(
                                    provider,
                                    instrumentToken,
                                    symbol,
                                    candle,
                                    reviewed,
                                    decision,
                                    analysis,
                                    null));
        }
    }

    private boolean unconfirmedRetestEnded(OpeningRangeRetest.Evaluation retest) {
        return retest != null
                && (retest.stage() == OpeningRangeRetest.Stage.EXPIRED
                        || retest.stage() == OpeningRangeRetest.Stage.INVALIDATED
                        || retest.stage() == OpeningRangeRetest.Stage.TOO_EXTENDED)
                && !retest.setup().confirmed();
    }

    private String retestDecision(OpeningRangeRetest.Stage stage) {
        return switch (stage) {
            case NO_FRESH_BREAKOUT -> "NO_FRESH_BREAKOUT";
            case WAITING -> "WAITING_FOR_RETEST";
            case EXPIRED -> "RETEST_EXPIRED";
            case INVALIDATED, TOO_EXTENDED -> "RETEST_INVALIDATED";
            case ALREADY_CONFIRMED -> "RETEST_ALREADY_CONFIRMED";
            case INCOMPLETE_DATA -> "INCOMPLETE_DATA";
            case CONFIRMED -> "BLOCKED";
        };
    }

    private String describeRetest(
            OpeningRangeRetest.Evaluation retest,
            Candle previous,
            Candle candle,
            TradeSignal scan) {
        return switch (retest.stage()) {
            case NO_FRESH_BREAKOUT ->
                    "The previous candle closed outside the opening range (%s vs %s–%s)."
                                    .formatted(
                                            previous.close().toPlainString(),
                                            scan.openingRangeLow().toPlainString(),
                                            scan.openingRangeHigh().toPlainString())
                            + " A fresh breakout needs a prior close inside the range.";
            case WAITING ->
                    "Waiting for a later candle to retest breakout level "
                            + retest.setup().level().toPlainString()
                            + " and close on the breakout side.";
            case INVALIDATED -> invalidatedRetestReason(retest.setup(), candle, scan);
            case TOO_EXTENDED ->
                    "Retest cancelled. Candle %s %s crossed the entry cap %s."
                            .formatted(
                                    retest.setup().side() == OrderSide.BUY ? "high" : "low",
                                    (retest.setup().side() == OrderSide.BUY ? candle.high() : candle.low())
                                            .toPlainString(),
                                    retest.setup().entryCap().toPlainString());
            case EXPIRED -> "The three-candle window ended without a confirmed retest.";
            case ALREADY_CONFIRMED -> "This breakout already had one confirmed retest.";
            case INCOMPLETE_DATA ->
                    "Retest evaluation needs the full opening range and consecutive completed"
                            + " candles.";
            case CONFIRMED -> "Retest confirmed.";
        };
    }

    private String retestPriceBlock(OpeningRangeRetest.Evaluation retest, BigDecimal price) {
        if (retest.exceedsEntryCap(price)) {
            return "Live price %s crossed the retest entry cap %s."
                    .formatted(price.toPlainString(), retest.setup().entryCap().toPlainString());
        }
        return "Live price had reached the stop level when the retest candle completed"
                + " (live price %s, stop %s)."
                        .formatted(price.toPlainString(), retest.setup().level().toPlainString());
    }

    private String invalidatedRetestReason(
            OpeningRangeRetest.Setup setup, Candle candle, TradeSignal scan) {
        boolean isLong = setup.side() == OrderSide.BUY;
        var currentLevel = isLong ? scan.openingRangeHigh() : scan.openingRangeLow();
        if (currentLevel.compareTo(setup.level()) != 0) {
            return "The opening-range level changed from %s to %s."
                    .formatted(setup.level().toPlainString(), currentLevel.toPlainString());
        }
        return "The opening-range level no longer holds. Close %s had to stay %s %s."
                .formatted(
                        candle.close().toPlainString(),
                        isLong ? "above" : "below",
                        setup.level().toPlainString());
    }

    private String retestAnalysis(
            List<Candle> history,
            TradeSignal signal,
            OpeningRangeRetest.Evaluation retest,
            String decision,
            String reason) {
        Candle candle = history.getLast();
        String levels =
                """
                Signal %s · Previous close %s · Current close %s
                Candle low %s · High %s
                Opening range %s – %s · VWAP %s
                Candle volume %s · Baseline %s · Required volume %s\
                """
                        .formatted(
                                signal.type(),
                                history.get(history.size() - 2).close().toPlainString(),
                                candle.close().toPlainString(),
                                candle.low().toPlainString(),
                                candle.high().toPlainString(),
                                signal.openingRangeLow().toPlainString(),
                                signal.openingRangeHigh().toPlainString(),
                                signal.vwap().toPlainString(),
                                candle.volume(),
                                signal.averageVolume().toPlainString(),
                                signal.volumeThreshold().toPlainString());
        if (retest.setup() != null) {
            levels +=
                    "\nBreakout level "
                            + retest.setup().level().toPlainString()
                            + " · Breakout candle "
                            + retest.setup().breakoutCandle().withOffsetSameInstant(INDIA_OFFSET);
            if ((retest.stage() == OpeningRangeRetest.Stage.WAITING
                            || retest.stage() == OpeningRangeRetest.Stage.EXPIRED)
                    && candle.timestamp().isAfter(retest.setup().breakoutCandle())) {
                var failures = retest.failedPriceChecks(candle, signal.vwap());
                if (!failures.isEmpty()) {
                    levels += "\n\nRetest checks on this candle\n" + String.join("\n", failures);
                }
            }
        }
        return levels + "\n\nDecision: " + decision + "\nReason: " + reason;
    }

    private void repairCandle(long token, String symbol, OffsetDateTime start, long generation) {
        CandleInterval interval = activeInterval;
        candleRepairs.submit(
                () -> {
                    if (!isCurrentSubscription(generation)) return;
                    try {
                        marketDataProvider
                                .historicalCandles(
                                        token,
                                        interval,
                                        start,
                                        start.plus(interval.candleDuration()))
                                .stream()
                                .filter(item -> item.timestamp().isEqual(start))
                                .findFirst()
                                .ifPresent(
                                        candle -> replaceHistoryCandle(symbol, candle, generation));
                    } catch (RuntimeException error) {
                        log.warn(
                                "Unable to restore partial candle for {} at {}",
                                symbol,
                                start,
                                error);
                    }
                });
    }

    private synchronized boolean isCurrentSubscription(long generation) {
        return generation == subscription;
    }

    private ScannerProperties.Settings currentRetestSettings() {
        var settings = scannerProperties.settings();
        if (!settings.equals(retestSettings)) {
            retests.reset();
            retestSettings = settings;
        }
        return settings;
    }

    private synchronized void replaceHistoryCandle(String symbol, Candle candle, long generation) {
        if (generation != subscription) return;
        List<Candle> history = candlesBySymbol.get(symbol);
        if (history == null
                || history.stream().anyMatch(item -> item.timestamp().isEqual(candle.timestamp())))
            return;
        history.add(candle);
        history.sort(Comparator.comparing(Candle::timestamp));
        if (history.getLast().timestamp().isEqual(candle.timestamp())) {
            retests.restore(
                    symbol,
                    history,
                    sessionStart(),
                    activeInterval.candleDuration(),
                    currentRetestSettings(),
                    signalEngine);
        }
        if (paper.enabled()) paper.repairHistory(symbol, candle);
    }
}
