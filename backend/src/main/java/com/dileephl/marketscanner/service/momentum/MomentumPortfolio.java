package com.dileephl.marketscanner.service.momentum;

import com.dileephl.marketscanner.service.momentum.DailyPrices.Series;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

/**
 * Simulated long-only portfolio. Each review uses closes from before the session and trades at that
 * session's opening price, so a late run gives the same result as one on time.
 */
final class MomentumPortfolio {
    static final int POSITIONS = 20;
    static final int REVIEW_EVERY = 21;
    private static final int KEEP_WITHIN = 2 * POSITIONS;
    private static final BigDecimal SLIPPAGE = new BigDecimal("0.001");
    private static final BigDecimal CASH_BUFFER = new BigDecimal("0.995");
    private static final double SPLIT_TOLERANCE = 0.01;

    private final BigDecimal startingCapital;
    private final TreeMap<String, Holding> holdings = new TreeMap<>();
    private final List<Trade> trades = new ArrayList<>();
    private final List<DayValue> values = new ArrayList<>();
    private BigDecimal cash;
    private BigDecimal benchmarkStart;
    private LocalDate lastSession;
    private LocalDate lastReview;
    private int sessionsSinceReview;

    MomentumPortfolio(Account account, List<Holding> held) {
        startingCapital = account.startingCapital();
        cash = account.cash();
        benchmarkStart = account.benchmarkStart();
        lastSession = account.lastSession();
        lastReview = account.lastReview();
        sessionsSinceReview = account.sessionsSinceReview();
        held.forEach(holding -> holdings.put(holding.symbol(), holding));
    }

    static boolean reviewDue(Account account, int newSessions) {
        return account.lastReview() == null
                || account.sessionsSinceReview() + newSessions >= REVIEW_EVERY;
    }

    /**
     * Rescales holdings when the provider has restated past prices after a split or bonus. Call once
     * for each price download, before the first new session.
     */
    void applySplits(DailyPrices prices) {
        holdings.replaceAll(
                (symbol, holding) -> {
                    int at = prices.indexOf(holding.lastPriceOn());
                    Series series = prices.series(symbol);
                    if (at < 0 || series == null || Double.isNaN(series.close[at])) return holding;
                    double ratio = holding.lastPrice().doubleValue() / series.close[at];
                    if (Math.abs(ratio - 1) <= SPLIT_TOLERANCE) return holding;
                    long quantity = Math.max(1, Math.round(holding.quantity() * ratio));
                    return new Holding(
                            symbol,
                            quantity,
                            holding.cost(),
                            holding.boughtOn(),
                            price(series.close[at]),
                            holding.lastPriceOn());
                });
    }

    void advance(DailyPrices prices, Series benchmark, int session) {
        LocalDate date = prices.sessions().get(session);
        if (lastSession != null && !date.isAfter(lastSession)) {
            throw new IllegalArgumentException("Session " + date + " was already processed");
        }
        if (benchmarkStart == null) benchmarkStart = price(benchmark.open[session]);
        if (lastReview == null || sessionsSinceReview + 1 >= REVIEW_EVERY) {
            review(prices, session, date);
        } else {
            sessionsSinceReview++;
        }
        holdings.replaceAll(
                (symbol, holding) -> {
                    Series series = prices.series(symbol);
                    return series == null || Double.isNaN(series.close[session])
                            ? holding
                            : holding.pricedAt(price(series.close[session]), date);
                });
        BigDecimal benchmarkValue =
                startingCapital
                        .multiply(price(benchmark.close[session]))
                        .divide(benchmarkStart, 2, RoundingMode.HALF_UP);
        values.add(new DayValue(date, value(), benchmarkValue));
        lastSession = date;
    }

    private void review(DailyPrices prices, int session, LocalDate date) {
        List<String> ranked = MomentumRanking.rank(prices, session - 1);
        if (ranked.size() < POSITIONS) {
            throw new IllegalStateException(
                    "Only "
                            + ranked.size()
                            + " stocks had enough price history to rank; no review was made");
        }
        Set<String> wanted = new HashSet<>(ranked.subList(0, Math.min(KEEP_WITHIN, ranked.size())));
        for (Holding holding : List.copyOf(holdings.values())) {
            double open = openPrice(prices, holding.symbol(), session);
            // A suspended stock cannot be sold, so it stays until it trades again.
            if (!wanted.contains(holding.symbol()) && open > 0) sell(holding, open, date);
        }
        // Size against the opening value, so all buys use the same amount.
        BigDecimal total = cash;
        for (Holding holding : holdings.values()) {
            double open = openPrice(prices, holding.symbol(), session);
            BigDecimal mark = open > 0 ? price(open) : holding.lastPrice();
            total = total.add(mark.multiply(BigDecimal.valueOf(holding.quantity())));
        }
        BigDecimal slot = total.divide(BigDecimal.valueOf(POSITIONS), 2, RoundingMode.DOWN);
        for (String symbol : ranked.subList(0, POSITIONS)) {
            if (holdings.size() >= POSITIONS) break;
            double open = openPrice(prices, symbol, session);
            if (!holdings.containsKey(symbol) && open > 0) buy(symbol, open, slot, date);
        }
        lastReview = date;
        sessionsSinceReview = 0;
    }

    private void sell(Holding holding, double open, LocalDate date) {
        BigDecimal fill = price(price(open).multiply(BigDecimal.ONE.subtract(SLIPPAGE)));
        BigDecimal amount = amount(fill, holding.quantity());
        BigDecimal charges = DeliveryCharges.onSell(amount);
        BigDecimal received = amount.subtract(charges);
        // Selling a nearly worthless holding can cost more than it returns.
        cash = cash.add(received).max(BigDecimal.ZERO);
        holdings.remove(holding.symbol());
        trades.add(
                new Trade(
                        date,
                        holding.symbol(),
                        "SELL",
                        holding.quantity(),
                        fill,
                        charges,
                        received.subtract(holding.cost())));
    }

    private void buy(String symbol, double open, BigDecimal slot, LocalDate date) {
        BigDecimal fill = price(price(open).multiply(BigDecimal.ONE.add(SLIPPAGE)));
        BigDecimal budget = slot.min(cash.multiply(CASH_BUFFER));
        long quantity = budget.divide(fill, 0, RoundingMode.DOWN).longValueExact();
        if (quantity == 0) return;
        BigDecimal amount = amount(fill, quantity);
        BigDecimal charges = DeliveryCharges.onBuy(amount);
        BigDecimal cost = amount.add(charges);
        cash = cash.subtract(cost);
        holdings.put(symbol, new Holding(symbol, quantity, cost, date, fill, date));
        trades.add(new Trade(date, symbol, "BUY", quantity, fill, charges, null));
    }

    private BigDecimal value() {
        return holdings.values().stream().map(Holding::value).reduce(cash, BigDecimal::add);
    }

    Account account(Account previous) {
        return new Account(
                previous.enabled(),
                startingCapital,
                cash,
                previous.startedOn(),
                lastSession,
                lastReview,
                sessionsSinceReview,
                benchmarkStart);
    }

    List<Holding> holdings() {
        return List.copyOf(holdings.values());
    }

    List<Trade> trades() {
        return List.copyOf(trades);
    }

    List<DayValue> values() {
        return List.copyOf(values);
    }

    private static double openPrice(DailyPrices prices, String symbol, int session) {
        Series series = prices.series(symbol);
        return series == null || Double.isNaN(series.open[session]) ? 0 : series.open[session];
    }

    private static BigDecimal amount(BigDecimal price, long quantity) {
        return price.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal price(double value) {
        return price(BigDecimal.valueOf(value));
    }

    private static BigDecimal price(BigDecimal value) {
        return value.setScale(4, RoundingMode.HALF_UP);
    }

    record Account(
            boolean enabled,
            BigDecimal startingCapital,
            BigDecimal cash,
            LocalDate startedOn,
            LocalDate lastSession,
            LocalDate lastReview,
            int sessionsSinceReview,
            BigDecimal benchmarkStart) {}

    record Holding(
            String symbol,
            long quantity,
            BigDecimal cost,
            LocalDate boughtOn,
            BigDecimal lastPrice,
            LocalDate lastPriceOn) {
        BigDecimal value() {
            return amount(lastPrice, quantity);
        }

        private Holding pricedAt(BigDecimal price, LocalDate date) {
            return new Holding(symbol, quantity, cost, boughtOn, price, date);
        }
    }

    record Trade(
            LocalDate date,
            String symbol,
            String side,
            long quantity,
            BigDecimal price,
            BigDecimal charges,
            BigDecimal realisedPnl) {}

    record DayValue(LocalDate date, BigDecimal portfolio, BigDecimal benchmark) {}
}
