package com.dileephl.marketscanner.service.live;

import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.live.ManualPullbackRules.Setup;
import com.dileephl.marketscanner.service.live.ManualPullbackRules.Strategy;
import com.dileephl.marketscanner.service.momentum.DeliveryCharges;
import com.dileephl.marketscanner.util.IntradayTradeEconomics;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Works out what a hand-placed trade on a suggestion would have made, from one-minute candles. The
 * live trial and the historical test both use it, so their results can be compared.
 */
final class SuggestionOutcome {
    static final BigDecimal AMOUNT = new BigDecimal("50000");
    static final int SWING_SESSIONS = 10;
    /** Time to read the alert and place the order, then how long the entry range stays usable. */
    private static final Duration REACTION = Duration.ofMinutes(1);
    private static final Duration ENTRY_WINDOW = Duration.ofMinutes(5);
    private static final BigDecimal SLIPPAGE = new BigDecimal("0.0003");
    private static final ZoneOffset INDIA = ZoneOffset.ofHoursMinutes(5, 30);

    enum Status {
        WAITING,
        MISSED,
        OPEN,
        TARGET,
        STOP,
        TIME_EXIT;

        boolean traded() {
            return this != WAITING && this != MISSED;
        }

        boolean settled() {
            return this != WAITING && this != OPEN;
        }
    }

    record Result(Status status, OffsetDateTime enteredAt, BigDecimal entry, OffsetDateTime exitedAt,
            BigDecimal exit, long quantity, BigDecimal charges, BigDecimal netPnl) {
        static Result untraded(Status status) {
            return new Result(status, null, null, null, null, 0, null, null);
        }
    }

    private SuggestionOutcome() {}

    static long quantity(BigDecimal price) {
        return Math.max(1, AMOUNT.divide(price, 0, RoundingMode.DOWN).longValue());
    }

    /**
     * @param minutes completed one-minute candles in time order, starting no later than the suggestion
     * @param squareOff when an intraday position is closed
     * @param dayOver whether the suggestion's trading day has ended, so no more candles will follow for it
     */
    static Result evaluate(Setup setup, OffsetDateTime suggestedAt, List<Candle> minutes, LocalTime squareOff,
            boolean dayOver) {
        OffsetDateTime earliest = suggestedAt.plus(REACTION);
        OffsetDateTime latest = earliest.plus(ENTRY_WINDOW);
        LocalDate day = suggestedAt.withOffsetSameInstant(INDIA).toLocalDate();
        boolean buy = setup.side() == OrderSide.BUY;
        boolean intraday = setup.strategy() != Strategy.SWING_PULLBACK;

        BigDecimal entry = null;
        OffsetDateTime enteredAt = null;
        Candle last = null;
        LocalDate session = null;
        int sessions = 0;
        for (Candle candle : minutes) {
            OffsetDateTime start = candle.timestamp().withOffsetSameInstant(INDIA);
            if (candle.volume() <= 0 || start.isBefore(suggestedAt)) continue;
            if (entry == null) {
                if (!start.isBefore(latest) || !start.toLocalDate().equals(day)
                        || (intraday && !start.toLocalTime().isBefore(squareOff))) {
                    return Result.untraded(Status.MISSED);
                }
                if (start.isBefore(earliest) || !setup.contains(candle.open())) {
                    if (setup.invalidated(candle.low()) || setup.invalidated(candle.high())) {
                        return Result.untraded(Status.MISSED);
                    }
                    continue;
                }
                entry = slip(candle.open(), buy);
                enteredAt = start;
            } else if (intraday && (!start.toLocalDate().equals(day) || !start.toLocalTime().isBefore(squareOff))) {
                // A candle from a later day means the closing minutes are missing, so use the last price.
                BigDecimal price = start.toLocalDate().equals(day) ? candle.open() : last.close();
                return closed(setup, Status.TIME_EXIT, enteredAt, entry, start, slip(price, !buy));
            }
            if (!start.toLocalDate().equals(session)) {
                session = start.toLocalDate();
                if (++sessions > SWING_SESSIONS) {
                    return closed(setup, Status.TIME_EXIT, enteredAt, entry, start, slip(candle.open(), !buy));
                }
            }
            // When one minute touches both prices, assume the stop came first.
            boolean stopped = buy ? candle.low().compareTo(setup.stop()) <= 0
                    : candle.high().compareTo(setup.stop()) >= 0;
            if (stopped) {
                BigDecimal price = buy ? candle.open().min(setup.stop()) : candle.open().max(setup.stop());
                return closed(setup, Status.STOP, enteredAt, entry, start, slip(price, !buy));
            }
            boolean reached = buy ? candle.high().compareTo(setup.target()) >= 0
                    : candle.low().compareTo(setup.target()) <= 0;
            if (reached) return closed(setup, Status.TARGET, enteredAt, entry, start, setup.target());
            last = candle;
        }
        boolean ended = dayOver && intraday;
        if (entry == null) return Result.untraded(dayOver ? Status.MISSED : Status.WAITING);
        return closed(setup, ended ? Status.TIME_EXIT : Status.OPEN, enteredAt, entry, last.timestamp(), slip(last.close(), !buy));
    }

    private static Result closed(Setup setup, Status status, OffsetDateTime enteredAt, BigDecimal entry,
            OffsetDateTime exitedAt, BigDecimal exit) {
        long quantity = quantity(entry);
        BigDecimal shares = BigDecimal.valueOf(quantity);
        BigDecimal charges = setup.strategy() == Strategy.SWING_PULLBACK
                ? DeliveryCharges.onBuy(entry.multiply(shares)).add(DeliveryCharges.onSell(exit.multiply(shares)))
                : IntradayTradeEconomics.estimatedCharges(entry, exit, setup.side(), quantity);
        BigDecimal move = setup.side() == OrderSide.BUY ? exit.subtract(entry) : entry.subtract(exit);
        return new Result(status, enteredAt, entry, exitedAt, exit, quantity, charges,
                move.multiply(shares).subtract(charges).setScale(2, RoundingMode.HALF_UP));
    }

    private static BigDecimal slip(BigDecimal price, boolean buying) {
        BigDecimal cost = price.multiply(SLIPPAGE);
        return (buying ? price.add(cost) : price.subtract(cost)).setScale(4, RoundingMode.HALF_UP);
    }
}
