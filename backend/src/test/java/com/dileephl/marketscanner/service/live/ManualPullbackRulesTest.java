package com.dileephl.marketscanner.service.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.live.ManualPullbackRules.Strategy;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

class ManualPullbackRulesTest {
    private static final OffsetDateTime OPEN = OffsetDateTime.parse("2026-12-21T09:15:00+05:30");

    @Test
    void longSetupUsesPullbackStopPriorHighAndRejectsAChasedEntry() {
        var setup = ManualPullbackRules.evaluate(bars(), Strategy.INTRADAY_PULLBACK);
        assertThat(setup).isNotNull();
        assertThat(setup.side()).isEqualTo(OrderSide.BUY);
        assertThat(setup.stop()).isEqualByComparingTo("106");
        assertThat(setup.target()).isEqualByComparingTo("128");
        assertThat(setup.contains(bd(112))).isTrue();
        assertThat(setup.rewardToRisk(bd(112))).isGreaterThan(BigDecimal.TWO);
        assertThat(setup.contains(bd(115))).isFalse();
        assertThat(setup.rewardToRisk(setup.entryHigh())).isGreaterThanOrEqualTo(BigDecimal.TWO);
    }

    @Test
    void mirroredIntradaySetupQualifiesShortAndDailyOnlyQualifiesLong() {
        var shortBars = bars().stream()
                .map(c -> new Candle(c.timestamp(), bd(250).subtract(c.open()), bd(250).subtract(c.low()),
                        bd(250).subtract(c.high()), bd(250).subtract(c.close()), c.volume()))
                .toList();
        var setup = ManualPullbackRules.evaluate(shortBars, Strategy.INTRADAY_PULLBACK);
        assertThat(setup).isNotNull();
        assertThat(setup.side()).isEqualTo(OrderSide.SELL);
        assertThat(setup.rewardToRisk(setup.entryLow())).isGreaterThanOrEqualTo(BigDecimal.TWO);
        assertThat(setup.contains(setup.entryLow().subtract(BigDecimal.ONE))).isFalse();
        assertThat(ManualPullbackRules.evaluate(shortBars, Strategy.SWING_PULLBACK)).isNull();
        assertThat(ManualPullbackRules.evaluate(bars(), Strategy.SWING_PULLBACK)).isNotNull();
    }

    @Test
    void incompleteBarsAndAnAlreadyReachedTargetDoNotQualify() {
        var missing = new ArrayList<>(bars());
        missing.remove(4);
        assertThat(ManualPullbackRules.evaluate(missing, Strategy.INTRADAY_PULLBACK)).isNull();
        var reached = new ArrayList<>(bars());
        reached.set(8, new Candle(OPEN.plusMinutes(40), bd(108), bd(128), bd(107), bd(112), 100));
        assertThat(ManualPullbackRules.evaluate(reached, Strategy.INTRADAY_PULLBACK)).isNull();
    }

    private List<Candle> bars() {
        return List.of(
                bar(0, 93, 96, 92, 95), bar(1, 95, 99, 94, 98), bar(2, 98, 104, 97, 103),
                bar(3, 103, 114, 102, 113), bar(4, 113, 119, 109, 117), bar(5, 117, 128, 110, 112),
                bar(6, 111, 112, 107, 109), bar(7, 109, 110, 106, 108), bar(8, 108, 115, 107, 113));
    }

    private Candle bar(int slot, int open, int high, int low, int close) {
        return new Candle(OPEN.plusMinutes(5L * slot), bd(open), bd(high), bd(low), bd(close), 100);
    }

    private BigDecimal bd(int value) {
        return BigDecimal.valueOf(value);
    }
}
