package com.dileephl.marketscanner.service.momentum;

import com.dileephl.marketscanner.service.momentum.MomentumPortfolio.Account;
import com.dileephl.marketscanner.service.momentum.MomentumPortfolio.DayValue;
import com.dileephl.marketscanner.service.momentum.MomentumPortfolio.Holding;
import com.dileephl.marketscanner.service.momentum.MomentumPortfolio.Trade;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Repository
public class MomentumPaperStore {
    private final JdbcTemplate jdbc;

    public MomentumPaperStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Account> account() {
        return jdbc
                .query(
                        "SELECT * FROM momentum_paper_account WHERE id = 1",
                        (row, index) ->
                                new Account(
                                        row.getBoolean("enabled"),
                                        row.getBigDecimal("starting_capital"),
                                        row.getBigDecimal("cash"),
                                        row.getObject("started_on", LocalDate.class),
                                        row.getObject("last_session", LocalDate.class),
                                        row.getObject("last_review", LocalDate.class),
                                        row.getInt("sessions_since_review"),
                                        row.getBigDecimal("benchmark_start")))
                .stream()
                .findFirst();
    }

    void create(BigDecimal capital, LocalDate startedOn) {
        jdbc.update(
                """
                INSERT INTO momentum_paper_account (id, enabled, starting_capital, cash, started_on)
                VALUES (1, TRUE, ?, ?, ?)
                ON CONFLICT (id) DO NOTHING
                """,
                capital,
                capital,
                startedOn);
    }

    void setEnabled(boolean enabled) {
        jdbc.update("UPDATE momentum_paper_account SET enabled = ? WHERE id = 1", enabled);
    }

    List<Holding> holdings() {
        return jdbc.query(
                "SELECT * FROM momentum_paper_holding ORDER BY symbol",
                (row, index) ->
                        new Holding(
                                row.getString("symbol"),
                                row.getLong("quantity"),
                                row.getBigDecimal("cost"),
                                row.getObject("bought_on", LocalDate.class),
                                row.getBigDecimal("last_price"),
                                row.getObject("last_price_on", LocalDate.class)));
    }

    List<Trade> recentTrades(int limit) {
        return jdbc.query(
                "SELECT * FROM momentum_paper_trade ORDER BY trade_date DESC, id DESC LIMIT ?",
                (row, index) ->
                        new Trade(
                                row.getObject("trade_date", LocalDate.class),
                                row.getString("symbol"),
                                row.getString("side"),
                                row.getLong("quantity"),
                                row.getBigDecimal("price"),
                                row.getBigDecimal("charges"),
                                row.getBigDecimal("realised_pnl")),
                limit);
    }

    BigDecimal totalCharges() {
        return jdbc.queryForObject(
                "SELECT COALESCE(SUM(charges), 0) FROM momentum_paper_trade", BigDecimal.class);
    }

    List<DayValue> values() {
        return jdbc.query(
                "SELECT * FROM momentum_paper_value ORDER BY session_date",
                (row, index) ->
                        new DayValue(
                                row.getObject("session_date", LocalDate.class),
                                row.getBigDecimal("portfolio_value"),
                                row.getBigDecimal("benchmark_value")));
    }

    /** Saves every processed session together, or none of them. */
    @Transactional
    public void save(MomentumPortfolio portfolio, Account previous) {
        Account next = portfolio.account(previous);
        int updated =
                jdbc.update(
                        """
                        UPDATE momentum_paper_account
                           SET cash = ?, last_session = ?, last_review = ?,
                               sessions_since_review = ?, benchmark_start = ?
                         WHERE id = 1 AND last_session IS NOT DISTINCT FROM ?::date
                        """,
                        next.cash(),
                        next.lastSession(),
                        next.lastReview(),
                        next.sessionsSinceReview(),
                        next.benchmarkStart(),
                        previous.lastSession());
        if (updated != 1) {
            throw new IllegalStateException("The momentum portfolio changed during the update");
        }
        jdbc.update("DELETE FROM momentum_paper_holding");
        for (Holding holding : portfolio.holdings()) {
            jdbc.update(
                    """
                    INSERT INTO momentum_paper_holding
                        (symbol, quantity, cost, bought_on, last_price, last_price_on)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    holding.symbol(),
                    holding.quantity(),
                    holding.cost(),
                    holding.boughtOn(),
                    holding.lastPrice(),
                    holding.lastPriceOn());
        }
        for (Trade trade : portfolio.trades()) {
            jdbc.update(
                    """
                    INSERT INTO momentum_paper_trade
                        (trade_date, symbol, side, quantity, price, charges, realised_pnl)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    trade.date(),
                    trade.symbol(),
                    trade.side(),
                    trade.quantity(),
                    trade.price(),
                    trade.charges(),
                    trade.realisedPnl());
        }
        for (DayValue value : portfolio.values()) {
            jdbc.update(
                    """
                    INSERT INTO momentum_paper_value (session_date, portfolio_value, benchmark_value)
                    VALUES (?, ?, ?)
                    """,
                    value.date(),
                    value.portfolio(),
                    value.benchmark());
        }
    }
}
