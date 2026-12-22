package com.dileephl.marketscanner.service.momentum;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.dileephl.marketscanner.config.MarketSessionProperties;
import com.dileephl.marketscanner.entity.MarketInstrumentEntity;
import com.dileephl.marketscanner.integration.marketdata.MarketDataProvider;
import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.repository.MarketInstrumentRepository;
import com.dileephl.marketscanner.service.MarketSessionService;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.momentum.MomentumPortfolio.Account;
import com.dileephl.marketscanner.service.momentum.MomentumPortfolio.Holding;

import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntToDoubleFunction;

class MomentumPaperTest {
    private static final ZoneOffset IST = ZoneOffset.ofHoursMinutes(5, 30);
    private static final int DAYS = 310;
    private static final int FIRST = 270;
    private static final BigDecimal CAPITAL = new BigDecimal("200000.00");
    private final List<LocalDate> sessions = weekdays();

    @Test
    void hasNoRouteToTheBroker() throws IOException {
        Path classes = Path.of("target/classes/com/dileephl/marketscanner/");
        List<Path> compiled = new ArrayList<>();
        for (String folder : List.of("service/momentum", "controller", "dto")) {
            try (var files = Files.list(classes.resolve(folder))) {
                files.filter(
                                file ->
                                        folder.endsWith("momentum")
                                                || file.getFileName()
                                                        .toString()
                                                        .startsWith("MomentumPaper"))
                        .forEach(compiled::add);
            }
        }
        assertThat(compiled).hasSizeGreaterThan(8);
        for (Path file : compiled) {
            assertThat(new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1))
                    .as(file.toString())
                    .doesNotContain("/execution/")
                    .doesNotContain("BrokerOrder")
                    .doesNotContain("OrderExecution")
                    .doesNotContain("integration/zerodha");
        }
    }

    @Test
    void ranksByReturnForVolatilityWithoutTheLatestMonthOrLaterPrices() {
        var prices = new DailyPrices(sessions);
        prices.add("STEADY", stock(i -> 100 * Math.pow(1.002, i), .005));
        prices.add("SLOW", stock(i -> 100 * Math.pow(1.0005, i), .005));
        // The same return as STEADY, but the swings push it below a calmer, slower stock.
        prices.add("JUMPY", stock(i -> 100 * Math.pow(1.002, i), .03));
        // Only the latest month rises, so it must not count.
        prices.add("LATE", stock(i -> i < FIRST - 20 ? 100 : 100 * Math.pow(1.02, i - FIRST + 20), .005));
        prices.add("CASHLIKE", stock(i -> 1000 + i * .1, 0));
        prices.add("UNADJUSTED", stock(i -> (i < 200 ? 500 : 100) * Math.pow(1.002, i), .005));

        List<String> ranked = MomentumRanking.rank(prices, FIRST - 1);

        assertThat(ranked).containsExactly("STEADY", "SLOW", "JUMPY", "LATE");

        prices.add("SLOW", stock(i -> i < FIRST ? 100 * Math.pow(1.0005, i) : 9000, .005));
        assertThat(MomentumRanking.rank(prices, FIRST - 1)).isEqualTo(ranked);
        assertThat(MomentumRanking.rank(prices, MomentumRanking.LOOKBACK - 1)).isEmpty();
    }

    @Test
    void buysAtTheOpenAndReviewsAgainAfter21Sessions() {
        DailyPrices prices = market(45);
        var portfolio = new MomentumPortfolio(account(), List.of());
        var benchmark = benchmark();

        for (int day = FIRST; day < FIRST + 21; day++) portfolio.advance(prices, benchmark, day);

        assertThat(portfolio.holdings()).hasSize(20);
        assertThat(portfolio.trades()).hasSize(20).allMatch(trade -> trade.side().equals("BUY"));
        var first = portfolio.trades().getFirst();
        double open = prices.series(first.symbol()).open[FIRST];
        assertThat(first.date()).isEqualTo(sessions.get(FIRST));
        assertThat(first.price().doubleValue()).isCloseTo(open * 1.001, within(.001));
        assertThat(portfolio.account(account()).cash()).isNotNegative();
        assertThat(portfolio.account(account()).sessionsSinceReview()).isEqualTo(20);
        assertThat(portfolio.values().getFirst().benchmark()).isEqualByComparingTo("202000");

        portfolio.advance(prices, benchmark, FIRST + 21);
        assertThat(portfolio.account(account()).lastReview()).isEqualTo(sessions.get(FIRST + 21));
        assertThatThrownBy(() -> portfolio.advance(prices, benchmark, FIRST + 21))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sellsWhatLeftTheTop40ButKeepsSuspendedStocks() {
        DailyPrices prices = market(45);
        LocalDate before = sessions.get(FIRST - 1);
        prices.add("FALLEN", stock(i -> 400 * Math.pow(.998, i), .005));
        prices.add("HALTED", stock(i -> 400 * Math.pow(.998, i), .005).subList(0, FIRST - 5));
        var held =
                List.of(
                        holding("FALLEN", 10, prices.series("FALLEN").close[FIRST - 1], before),
                        holding("HALTED", 10, 230, before));
        var portfolio = new MomentumPortfolio(account(), held);

        portfolio.advance(prices, benchmark(), FIRST);

        assertThat(portfolio.trades().getFirst().symbol()).isEqualTo("FALLEN");
        assertThat(portfolio.trades().getFirst().side()).isEqualTo("SELL");
        assertThat(portfolio.holdings())
                .hasSize(20)
                .extracting(Holding::symbol)
                .contains("HALTED")
                .doesNotContain("FALLEN");
    }

    @Test
    void keepsValueWhenPastPricesAreRestatedForASplit() {
        LocalDate last = sessions.get(FIRST - 1);
        var prices = new DailyPrices(sessions);
        prices.add("SPLIT", stock(i -> 100, 0));
        var holding = holding("SPLIT", 7, 500, last);
        var portfolio = new MomentumPortfolio(account(), List.of(holding));

        portfolio.applySplits(prices);

        Holding adjusted = portfolio.holdings().getFirst();
        assertThat(adjusted.quantity()).isEqualTo(35);
        assertThat(adjusted.value()).isEqualByComparingTo(holding.value());
        assertThat(adjusted.cost()).isEqualByComparingTo(holding.cost());
    }

    @Test
    void chargesMatchZerodhaDeliveryRates() {
        assertThat(DeliveryCharges.onBuy(new BigDecimal("10000"))).isEqualByComparingTo("11.87");
        assertThat(DeliveryCharges.onSell(new BigDecimal("10000"))).isEqualByComparingTo("25.71");
    }

    @Test
    void ranksOnlyOrdinaryShares() {
        assertThat(MomentumPaperService.isStock(instrument("RELIANCE", "RELIANCE INDUSTRIES"))).isTrue();
        assertThat(MomentumPaperService.isStock(instrument("BAJAJ-AUTO", "BAJAJ AUTO"))).isTrue();
        assertThat(MomentumPaperService.isStock(instrument("HDFCAMC", "HDFC AMC"))).isTrue();
        assertThat(MomentumPaperService.isStock(instrument("NIFTYBEES", "NIPPON AMC - NIFTY"))).isFalse();
        assertThat(MomentumPaperService.isStock(instrument("CPSEFUND", "NIPPON AMC - CPSE"))).isFalse();
        assertThat(MomentumPaperService.isStock(instrument("SMALLCO-SM", "SMALL CO"))).isFalse();
        assertThat(MomentumPaperService.isStock(instrument("754GS2036-GS", ""))).isFalse();
    }

    @Test
    void savesNothingWhenKiteIsUnavailableAndWaitsDuringMarketHours() {
        var feed = mock(MarketDataProvider.class);
        var store = mock(MomentumPaperStore.class);
        when(store.account()).thenReturn(Optional.of(account()));
        when(feed.historicalCandles(anyLong(), any(), any(), any()))
                .thenThrow(new IllegalStateException("Kite login needed"));

        assertThatThrownBy(() -> service(feed, store, "2026-03-04T20:00").update())
                .hasMessage("Kite login needed");
        verify(store, never()).save(any(), any());

        var untouched = mock(MarketDataProvider.class);
        service(untouched, store, "2026-03-04T11:00").update();
        verifyNoInteractions(untouched);
    }

    @Test
    void catchesUpEveryMissedSessionInOneSave() {
        var feed = mock(MarketDataProvider.class);
        var store = mock(MomentumPaperStore.class);
        LocalDate last = sessions.getLast();
        var started = account(sessions.get(FIRST - 1));
        when(store.account()).thenReturn(Optional.of(started));
        when(feed.providerName()).thenReturn("TEST");
        when(feed.historicalCandles(eq(256265L), eq(CandleInterval.DAY), any(), any()))
                .thenReturn(stock(i -> 100, 0));
        List<MarketInstrumentEntity> listed = new ArrayList<>();
        for (int n = 0; n < 45; n++) {
            double growth = 1 + n * .0001;
            listed.add(instrument("STOCK" + n, "COMPANY " + n, n + 1));
            when(feed.historicalCandles(eq((long) n + 1), any(), any(), any()))
                    .thenReturn(stock(i -> 100 * Math.pow(growth, i), .005));
        }

        service(feed, store, last.plusDays(1) + "T20:00", listed).update();

        var saved = ArgumentCaptor.forClass(MomentumPortfolio.class);
        verify(store).save(saved.capture(), eq(started));
        assertThat(saved.getValue().values()).hasSize(DAYS - FIRST);
        assertThat(saved.getValue().holdings()).hasSize(20);
    }

    private MomentumPaperService service(
            MarketDataProvider feed, MomentumPaperStore store, String time) {
        return service(feed, store, time, List.of());
    }

    private MomentumPaperService service(
            MarketDataProvider feed,
            MomentumPaperStore store,
            String time,
            List<MarketInstrumentEntity> listed) {
        var instruments = mock(MarketInstrumentRepository.class);
        when(instruments.findByProviderAndExchangeOrderByTradingsymbolAsc(any(), any()))
                .thenReturn(listed);
        var hours = new MarketSessionProperties();
        var clock =
                Clock.fixed(
                        LocalDateTime.parse(time).toInstant(IST),
                        ZoneId.of("Asia/Kolkata"));
        return new MomentumPaperService(
                feed, instruments, new MarketSessionService(hours), hours, store, clock);
    }

    private static MarketInstrumentEntity instrument(String symbol, String name) {
        return instrument(symbol, name, 1);
    }

    private static MarketInstrumentEntity instrument(String symbol, String name, long token) {
        return new MarketInstrumentEntity(
                "TEST", token, "NSE", "NSE", symbol, name, "EQ", BigDecimal.ONE, 1, null);
    }

    private Account account() {
        return account(sessions.getFirst());
    }

    private static Account account(LocalDate started) {
        return new Account(true, CAPITAL, CAPITAL, started, null, null, 0, null);
    }

    private static Holding holding(String symbol, long quantity, double price, LocalDate on) {
        BigDecimal last = BigDecimal.valueOf(price).setScale(4, RoundingMode.HALF_UP);
        return new Holding(symbol, quantity, last.multiply(BigDecimal.valueOf(quantity)), on, last, on);
    }

    private DailyPrices market(int stocks) {
        var prices = new DailyPrices(sessions);
        for (int n = 0; n < stocks; n++) {
            double growth = 1 + n * .0001;
            prices.add("STOCK" + n, stock(i -> 100 * Math.pow(growth, i), .005));
        }
        return prices;
    }

    private DailyPrices.Series benchmark() {
        var prices = new DailyPrices(sessions);
        prices.add("INDEX", candles(i -> 1000, i -> 1010));
        return prices.series("INDEX");
    }

    /** Opens at the trend and closes a little above or below it on alternate days. */
    private List<Candle> stock(IntToDoubleFunction trend, double swing) {
        return candles(trend, i -> trend.applyAsDouble(i) * (i % 2 == 0 ? 1 + swing : 1 - swing));
    }

    private List<Candle> candles(IntToDoubleFunction open, IntToDoubleFunction close) {
        List<Candle> candles = new ArrayList<>();
        for (int i = 0; i < sessions.size(); i++) {
            BigDecimal start = BigDecimal.valueOf(open.applyAsDouble(i));
            BigDecimal end = BigDecimal.valueOf(close.applyAsDouble(i));
            candles.add(
                    new Candle(
                            sessions.get(i).atStartOfDay().atOffset(IST),
                            start,
                            start.max(end),
                            start.min(end),
                            end,
                            100_000));
        }
        return candles;
    }

    private static List<LocalDate> weekdays() {
        return LocalDate.of(2025, 1, 1)
                .datesUntil(LocalDate.of(2027, 1, 1))
                .filter(
                        date ->
                                date.getDayOfWeek() != DayOfWeek.SATURDAY
                                        && date.getDayOfWeek() != DayOfWeek.SUNDAY)
                .limit(DAYS)
                .toList();
    }

    private static Offset<Double> within(double value) {
        return Offset.offset(value);
    }
}
