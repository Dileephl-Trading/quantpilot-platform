package com.dileephl.marketscanner.service.momentum;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Zerodha equity-delivery charges on NSE, from zerodha.com/charges as of December 2026. */
public final class DeliveryCharges {
    private static final BigDecimal STT = new BigDecimal("0.001");
    private static final BigDecimal STAMP_ON_BUY = new BigDecimal("0.00015");
    // NSE 0.00307% plus SEBI Rs 10 per crore, with 18% GST on both.
    private static final BigDecimal EXCHANGE = new BigDecimal("0.0000317");
    private static final BigDecimal GST = new BigDecimal("1.18");
    private static final BigDecimal DEPOSITORY_PER_SALE = new BigDecimal("15.34");

    private DeliveryCharges() {}

    public static BigDecimal onBuy(BigDecimal value) {
        return rupees(value.multiply(STT.add(STAMP_ON_BUY).add(EXCHANGE.multiply(GST))));
    }

    public static BigDecimal onSell(BigDecimal value) {
        return rupees(value.multiply(STT.add(EXCHANGE.multiply(GST))).add(DEPOSITORY_PER_SALE));
    }

    private static BigDecimal rupees(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }
}
