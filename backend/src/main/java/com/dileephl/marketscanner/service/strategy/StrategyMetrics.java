package com.dileephl.marketscanner.service.strategy;

import com.dileephl.marketscanner.dto.StrategyResearchView.Breakdown;
import com.dileephl.marketscanner.dto.StrategyResearchView.Metrics;
import com.dileephl.marketscanner.service.strategy.StrategyBook.Trade;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.TreeMap;

final class StrategyMetrics {
    private int sessions;
    private int candidates;
    private int trades;
    private int wins;
    private int earlyStops;
    private int missingExits;
    private BigDecimal winningTradesPnl = BigDecimal.ZERO;
    private BigDecimal losingTradesPnl = BigDecimal.ZERO;
    private BigDecimal gross = BigDecimal.ZERO;
    private BigDecimal net = BigDecimal.ZERO;
    private double squaredSessions;
    private BigDecimal peak = BigDecimal.ZERO;
    private BigDecimal drawdown = BigDecimal.ZERO;
    private BigDecimal worst = BigDecimal.ZERO;
    private final Map<String, Bucket> bySide = new TreeMap<>();
    private final Map<String, Bucket> bySector = new TreeMap<>();

    void add(StrategyBook book) {
        BigDecimal sessionNet = BigDecimal.ZERO;
        candidates += book.candidates();
        for (Trade trade : book.trades()) {
            sessionNet = sessionNet.add(trade.netPnl());
            gross = gross.add(trade.grossPnl());
            trades++;
            if (trade.netPnl().signum() > 0) {
                wins++;
                winningTradesPnl = winningTradesPnl.add(trade.netPnl());
            } else if (trade.netPnl().signum() < 0) {
                losingTradesPnl = losingTradesPnl.add(trade.netPnl());
            }
            if (trade.reason().equals("DATA_ENDED")) missingExits++;
            if (trade.reason().equals("STOP")
                    && !trade.exitedAt().isAfter(trade.enteredAt().plusMinutes(10))) earlyStops++;
            bySide.computeIfAbsent(trade.side().name(), ignored -> new Bucket()).add(trade);
            bySector.computeIfAbsent(trade.sector(), ignored -> new Bucket()).add(trade);
        }
        net = net.add(sessionNet);
        squaredSessions += sessionNet.doubleValue() * sessionNet.doubleValue();
        worst = sessions == 0 ? sessionNet : worst.min(sessionNet);
        sessions++;
        peak = peak.max(net);
        drawdown = drawdown.max(peak.subtract(net));
    }

    Metrics view() {
        return new Metrics(
                sessions,
                candidates,
                trades,
                wins,
                money(winningTradesPnl),
                money(losingTradesPnl),
                money(gross),
                money(gross.subtract(net)),
                money(net),
                sessionTStat(),
                average(trades),
                average(sessions),
                money(drawdown),
                money(worst),
                earlyStops,
                missingExits,
                bySide.entrySet().stream()
                        .map(entry -> entry.getValue().view(entry.getKey()))
                        .toList(),
                bySector.entrySet().stream()
                        .map(entry -> entry.getValue().view(entry.getKey()))
                        .toList());
    }

    /** Mean session result divided by its standard error, or null with too little variation. */
    private BigDecimal sessionTStat() {
        if (sessions < 2) return null;
        double mean = net.doubleValue() / sessions;
        double variance = (squaredSessions - sessions * mean * mean) / (sessions - 1);
        if (variance <= 1e-9) return null;
        return BigDecimal.valueOf(mean / Math.sqrt(variance / sessions))
                .setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal average(int count) {
        return count == 0
                ? BigDecimal.ZERO
                : net.divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal money(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP);
    }

    private static final class Bucket {
        private int trades;
        private BigDecimal net = BigDecimal.ZERO;

        private void add(Trade trade) {
            trades++;
            net = net.add(trade.netPnl());
        }

        private Breakdown view(String name) {
            return new Breakdown(name, trades, money(net));
        }
    }
}
