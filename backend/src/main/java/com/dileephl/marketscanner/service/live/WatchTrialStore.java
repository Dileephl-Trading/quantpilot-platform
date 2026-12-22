package com.dileephl.marketscanner.service.live;

import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.live.ManualPullbackRules.Setup;
import com.dileephl.marketscanner.service.live.ManualPullbackRules.Strategy;
import com.dileephl.marketscanner.service.live.SuggestionOutcome.Result;
import com.dileephl.marketscanner.service.live.SuggestionOutcome.Status;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

@Repository
class WatchTrialStore {
    private static final String ROWS = """
            SELECT s.*, o.status, o.entered_at, o.entry_price, o.exited_at, o.exit_price, o.quantity,
                   o.charges, o.net_pnl, o.evaluated_at
            FROM manual_watch_setup s
            LEFT JOIN manual_watch_outcome o USING (provider, instrument_token, strategy, candle_start)
            WHERE provider = ? AND s.qualified_at >= ? AND s.qualified_at < ?
            """;

    private final JdbcTemplate jdbc;

    WatchTrialStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record Trial(LocalDate startedOn, LocalDate endsOn, BigDecimal benchmarkStart, BigDecimal benchmarkLatest,
            LocalDate benchmarkOn) {}

    /** @param result null until the first evaluation */
    record Row(String provider, long token, String symbol, OffsetDateTime suggestedAt, Setup setup, Result result,
            OffsetDateTime evaluatedAt) {}

    Optional<Trial> trial() {
        return jdbc.query("SELECT * FROM watch_trial WHERE id = 1", (row, index) -> new Trial(
                row.getObject("started_on", LocalDate.class), row.getObject("ends_on", LocalDate.class),
                row.getBigDecimal("benchmark_start"), row.getBigDecimal("benchmark_latest"),
                row.getObject("benchmark_on", LocalDate.class))).stream().findFirst();
    }

    /** Starts a new window. Earlier suggestions and their results stay in the database. */
    void begin(LocalDate startedOn, LocalDate endsOn) {
        jdbc.update("""
                INSERT INTO watch_trial (id, started_on, ends_on) VALUES (1, ?, ?)
                ON CONFLICT (id) DO UPDATE SET started_on = EXCLUDED.started_on, ends_on = EXCLUDED.ends_on,
                    benchmark_start = NULL, benchmark_latest = NULL, benchmark_on = NULL
                """, startedOn, endsOn);
    }

    void saveBenchmark(LocalDate startedOn, BigDecimal start, BigDecimal latest, LocalDate on) {
        jdbc.update("""
                UPDATE watch_trial SET benchmark_start = ?, benchmark_latest = ?, benchmark_on = ?
                WHERE id = 1 AND started_on = ?
                """, start, latest, on, startedOn);
    }

    List<Row> suggestions(String provider, OffsetDateTime from, OffsetDateTime before) {
        return jdbc.query(ROWS + " ORDER BY s.qualified_at DESC, s.symbol, strategy", (row, index) -> read(row),
                provider, from, before);
    }

    List<Row> unsettled(String provider, OffsetDateTime from, OffsetDateTime before) {
        return jdbc.query(ROWS + " AND (o.status IS NULL OR o.status IN ('WAITING', 'OPEN')) ORDER BY s.qualified_at",
                (row, index) -> read(row), provider, from, before);
    }

    void save(Row row, Result result, OffsetDateTime now) {
        jdbc.update("""
                INSERT INTO manual_watch_outcome (provider, instrument_token, strategy, candle_start, status,
                    entered_at, entry_price, exited_at, exit_price, quantity, charges, net_pnl, evaluated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (provider, instrument_token, strategy, candle_start) DO UPDATE SET
                    status = EXCLUDED.status, entered_at = EXCLUDED.entered_at, entry_price = EXCLUDED.entry_price,
                    exited_at = EXCLUDED.exited_at, exit_price = EXCLUDED.exit_price, quantity = EXCLUDED.quantity,
                    charges = EXCLUDED.charges, net_pnl = EXCLUDED.net_pnl, evaluated_at = EXCLUDED.evaluated_at
                """, row.provider(), row.token(), row.setup().strategy().name(), row.setup().candleStart(),
                result.status().name(), result.enteredAt(), result.entry(), result.exitedAt(), result.exit(),
                result.quantity(), result.charges(), result.netPnl(), now);
    }

    private static Row read(ResultSet row) throws SQLException {
        String status = row.getString("status");
        var setup = new Setup(Strategy.valueOf(row.getString("strategy")),
                "WATCH_LONG".equals(row.getString("signal_type")) ? OrderSide.BUY : OrderSide.SELL,
                row.getObject("candle_start", OffsetDateTime.class), row.getBigDecimal("entry_low"),
                row.getBigDecimal("entry_high"), row.getBigDecimal("stop_loss"), row.getBigDecimal("target_price"));
        var result = status == null ? null : new Result(Status.valueOf(status),
                row.getObject("entered_at", OffsetDateTime.class), row.getBigDecimal("entry_price"),
                row.getObject("exited_at", OffsetDateTime.class), row.getBigDecimal("exit_price"),
                row.getLong("quantity"), row.getBigDecimal("charges"), row.getBigDecimal("net_pnl"));
        return new Row(row.getString("provider"), row.getLong("instrument_token"), row.getString("symbol"),
                row.getObject("qualified_at", OffsetDateTime.class), setup, result,
                row.getObject("evaluated_at", OffsetDateTime.class));
    }
}
