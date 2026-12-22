package com.dileephl.marketscanner.util;

import com.dileephl.marketscanner.model.OrderSide;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

public final class IntradayTradeEconomics {
    private static final BigDecimal BROKERAGE_RATE = new BigDecimal("0.0003");
    private static final BigDecimal BROKERAGE_CAP = new BigDecimal("20");
    private static final BigDecimal EXCHANGE_AND_SEBI_RATE = new BigDecimal("0.0000317");
    private static final BigDecimal GST_MULTIPLIER = new BigDecimal("1.18");
    private static final BigDecimal STAMP_RATE = new BigDecimal("0.00003");
    private static final BigDecimal STT_RATE = new BigDecimal("0.00025");
    private static final BigDecimal MIN_PER_SHARE = BigDecimal.ONE;
    private static final BigDecimal MAX_CHARGES_TO_RISK = new BigDecimal("0.25");

    private IntradayTradeEconomics() {}

    public static Optional<String> entryBlock(
            BigDecimal entry, BigDecimal stop, BigDecimal target, OrderSide side, long quantity) {
        BigDecimal stopDistance = entry.subtract(stop).abs();
        if (stopDistance.compareTo(MIN_PER_SHARE) < 0) {
            return Optional.of("Planned stop distance %s INR per share is below 1 INR."
                    .formatted(stopDistance.stripTrailingZeros().toPlainString()));
        }
        BigDecimal targetReward = side == OrderSide.BUY
                ? target.subtract(entry)
                : entry.subtract(target);
        BigDecimal shares = BigDecimal.valueOf(quantity);
        BigDecimal plannedRisk = stopDistance.multiply(shares);
        BigDecimal stopCharges = estimatedCharges(entry, stop, side, quantity);
        if (stopCharges.compareTo(plannedRisk.multiply(MAX_CHARGES_TO_RISK)) > 0) {
            return Optional.of(
                    "Estimated round-trip charges %s INR exceed 25%% of the planned risk %s INR."
                            .formatted(
                                    stopCharges.toPlainString(),
                                    plannedRisk.setScale(2, RoundingMode.HALF_UP).toPlainString()));
        }
        BigDecimal netReward = targetReward.multiply(shares)
                .subtract(estimatedCharges(entry, target, side, quantity));
        if (netReward.compareTo(shares.multiply(MIN_PER_SHARE)) < 0) {
            return Optional.of("Estimated net target reward %s INR per share is below 1 INR."
                    .formatted(netReward.divide(shares, 4, RoundingMode.HALF_UP)
                            .stripTrailingZeros().toPlainString()));
        }
        return Optional.empty();
    }

    public static BigDecimal estimatedCharges(BigDecimal entry, BigDecimal exit, OrderSide side, long quantity) {
        BigDecimal buy =
                (side == OrderSide.BUY ? entry : exit).multiply(BigDecimal.valueOf(quantity));
        BigDecimal sell =
                (side == OrderSide.SELL ? entry : exit).multiply(BigDecimal.valueOf(quantity));
        BigDecimal brokerage =
                buy.multiply(BROKERAGE_RATE)
                        .min(BROKERAGE_CAP)
                        .add(sell.multiply(BROKERAGE_RATE).min(BROKERAGE_CAP));
        return buy.add(sell)
                .multiply(EXCHANGE_AND_SEBI_RATE)
                .add(brokerage)
                .multiply(GST_MULTIPLIER)
                .add(buy.multiply(STAMP_RATE))
                .add(sell.multiply(STT_RATE))
                .setScale(2, RoundingMode.UP);
    }
}
