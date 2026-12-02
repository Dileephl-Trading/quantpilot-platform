package com.dileephl.marketscanner.dto;

import java.math.BigDecimal;

/** Broker-reported net position for one instrument and product. */
public record BrokerPosition(
        String symbol, String exchange, String product, long quantity, BigDecimal averagePrice) {
    public boolean open() {
        return quantity != 0 && symbol != null && !symbol.isBlank();
    }
}
