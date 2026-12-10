package com.dileephl.marketscanner.dto;

import com.dileephl.marketscanner.model.OrderSide;

import java.math.BigDecimal;

public record BrokerOrderRequest(
        String symbol,
        OrderSide side,
        long quantity,
        String orderType,
        BigDecimal price,
        BigDecimal triggerPrice,
        String product,
        String exchange,
        String validity,
        BigDecimal stopPrice,
        Integer validityTtlMinutes) {

    public BrokerOrderRequest(
            String symbol,
            OrderSide side,
            long quantity,
            String orderType,
            BigDecimal price,
            BigDecimal triggerPrice,
            String product,
            String exchange,
            String validity,
            BigDecimal stopPrice) {
        this(
                symbol,
                side,
                quantity,
                orderType,
                price,
                triggerPrice,
                product,
                exchange,
                validity,
                stopPrice,
                null);
    }
}
