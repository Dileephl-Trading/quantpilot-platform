package com.dileephl.marketscanner.service.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.live.ManualPullbackRules.Setup;
import com.dileephl.marketscanner.service.live.ManualPullbackRules.Strategy;
import com.dileephl.marketscanner.service.live.SuggestionOutcome.Result;
import com.dileephl.marketscanner.service.live.SuggestionOutcome.Status;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.stream.IntStream;

class SuggestionOutcomeTest {
    private static final OffsetDateTime AT = OffsetDateTime.parse("2026-12-22T10:20:07+05:30");
    private static final LocalTime SQUARE_OFF = LocalTime.of(15, 0);

    @Test
    void entersTheMinuteAfterTheAlertAndExitsAtTheTargetAfterCharges() {
        var result = score(buy(), false, bar("10:21", 100, 100, 100, 100), bar("10:22", 100.2, 101, 100, 101),
                bar("10:23", 101, 104.5, 101, 104));

        assertThat(result.status()).isEqualTo(Status.TARGET);
        assertThat(result.enteredAt().toLocalTime()).isEqualTo(LocalTime.of(10, 22));
        assertThat(result.entry()).isEqualByComparingTo("100.2301");
        assertThat(result.exit()).isEqualByComparingTo("104");
        assertThat(result.quantity()).isEqualTo(498);
        assertThat(result.charges()).isPositive();
        assertThat(result.netPnl()).isEqualByComparingTo(
                new BigDecimal("3.7699").multiply(new BigDecimal(498)).subtract(result.charges())
                        .setScale(2, java.math.RoundingMode.HALF_UP));
    }

    @Test
    void assumesTheStopCameFirstAndFillsAGapAtTheOpen() {
        assertThat(score(buy(), false, bar("10:22", 100, 105, 97, 100)).status()).isEqualTo(Status.STOP);
        var gap = score(buy(), false, bar("10:22", 100, 100, 100, 100), bar("10:23", 96, 97, 95, 96));
        assertThat(gap.exit()).isEqualByComparingTo("95.9712");
        assertThat(gap.netPnl()).isNegative();
    }

    @Test
    void scoresAShortInTheOppositeDirection() {
        var setup = new Setup(Strategy.OPENING_VOLUME_BREAKOUT, OrderSide.SELL, AT, bd(99.5), bd(100), bd(102), bd(96));
        var result = score(setup, false, bar("10:22", 99.8, 100, 99, 99), bar("10:23", 99, 99, 95, 95));
        assertThat(result.status()).isEqualTo(Status.TARGET);
        assertThat(result.netPnl()).isPositive();
        assertThat(score(setup, false, bar("10:22", 99.8, 102, 99, 99)).status()).isEqualTo(Status.STOP);
    }

    @Test
    void missesAnEntryThatRanAwayOrFailedBeforeItCouldBePlaced() {
        assertThat(score(buy(), false, bar("10:21", 100, 100, 97, 98), bar("10:22", 100, 100, 100, 100)).status())
                .isEqualTo(Status.MISSED);
        var away = IntStream.range(22, 30).mapToObj(m -> bar("10:" + m, 102, 102, 102, 102)).toArray(Candle[]::new);
        assertThat(score(buy(), false, away).status()).isEqualTo(Status.MISSED);
        assertThat(score(buy(), false, away[0]).status()).isEqualTo(Status.WAITING);
        assertThat(score(buy(), true, away[0]).status()).isEqualTo(Status.MISSED);
    }

    @Test
    void closesAnIntradayTradeAtSquareOffAndKeepsASwingTradeOpen() {
        var minutes = new Candle[] {bar("10:22", 100, 101, 100, 101), bar("15:00", 102, 102, 102, 102)};
        var intraday = score(buy(), true, minutes);
        assertThat(intraday.status()).isEqualTo(Status.TIME_EXIT);
        assertThat(intraday.exitedAt().toLocalTime()).isEqualTo(SQUARE_OFF);

        var swing = score(new Setup(Strategy.SWING_PULLBACK, OrderSide.BUY, AT, bd(99), bd(101), bd(98), bd(104)),
                true, minutes);
        assertThat(swing.status()).isEqualTo(Status.OPEN);
        assertThat(swing.charges()).isGreaterThan(intraday.charges());
    }

    @Test
    void closesASwingTradeAfterTenSessions() {
        var minutes = new ArrayList<Candle>();
        for (int day = 0; day < 12; day++) {
            minutes.add(new Candle(AT.withMinute(22).withSecond(0).plusDays(day), bd(100), bd(101), bd(99.5), bd(100), 5));
        }
        var setup = new Setup(Strategy.SWING_PULLBACK, OrderSide.BUY, AT, bd(99), bd(101), bd(98), bd(104));
        var result = SuggestionOutcome.evaluate(setup, AT, minutes, SQUARE_OFF, true);
        assertThat(result.status()).isEqualTo(Status.TIME_EXIT);
        assertThat(result.exitedAt().toLocalDate()).isEqualTo(AT.toLocalDate().plusDays(10));
    }

    @Test
    void ranksFirstCandlesAgainstTheirOwnHistoryAndPlansBothDirections() {
        var history = new HashMap<Long, List<Candle>>();
        for (long token = 1; token <= 7; token++) history.put(token, openings(15, 100 * token, token % 2 == 0));
        history.put(8L, openings(14, 5000, true));
        var leaders = OpeningVolumeLeaders.rank(history, AT.toLocalDate(), LocalTime.of(9, 15));

        assertThat(leaders).extracting(OpeningVolumeLeaders.Leader::token).containsExactly(7L, 6L, 5L, 4L, 3L);
        var up = leaders.get(1).setup();
        assertThat(up.side()).isEqualTo(OrderSide.BUY);
        assertThat(up.entryLow()).isEqualByComparingTo("102");
        assertThat(up.entryHigh()).isEqualByComparingTo("103");
        assertThat(up.stop()).isEqualByComparingTo("98");
        assertThat(up.target()).isEqualByComparingTo("110");
        var down = leaders.getFirst().setup();
        assertThat(down.side()).isEqualTo(OrderSide.SELL);
        assertThat(down.entryHigh()).isEqualByComparingTo("98");
        assertThat(down.target()).isEqualByComparingTo("90");
    }

    @Test
    void pricesAConfirmedRetestAndSkipsOneThatChargesWouldEat() {
        var setup = ManualPullbackRules.confirmedRetest(OrderSide.BUY, AT, bd(1000), bd(990));
        assertThat(setup.stop()).isEqualByComparingTo("990");
        assertThat(setup.target()).isEqualByComparingTo("1020");
        assertThat(setup.entryLow()).isEqualByComparingTo("995");
        assertThat(setup.entryHigh()).isEqualByComparingTo("1002.5");
        assertThat(ManualPullbackRules.confirmedRetest(OrderSide.BUY, AT, bd(1000), bd(998))).isNull();
        var sell = ManualPullbackRules.confirmedRetest(OrderSide.SELL, AT, bd(990), bd(1000));
        assertThat(sell.target()).isEqualByComparingTo("970");
        assertThat(sell.contains(bd(990))).isTrue();
    }

    private static List<Candle> openings(int days, long lastVolume, boolean up) {
        var today = AT.withHour(9).withMinute(15).withSecond(0);
        return IntStream.range(0, days).mapToObj(i -> new Candle(today.minusDays(i), bd(100), bd(102), bd(98),
                bd(up ? 101 : 99), i == 0 ? lastVolume : 100)).toList();
    }

    private static Setup buy() {
        return new Setup(Strategy.INTRADAY_PULLBACK, OrderSide.BUY, AT, bd(99), bd(101), bd(98), bd(104));
    }

    private static Result score(Setup setup, boolean dayOver, Candle... minutes) {
        return SuggestionOutcome.evaluate(setup, AT, List.of(minutes), SQUARE_OFF, dayOver);
    }

    private static Candle bar(String time, double open, double high, double low, double close) {
        return new Candle(OffsetDateTime.parse("2026-12-22T" + time + ":00+05:30"), bd(open), bd(high), bd(low),
                bd(close), 100);
    }

    private static BigDecimal bd(double value) {
        return BigDecimal.valueOf(value);
    }
}
