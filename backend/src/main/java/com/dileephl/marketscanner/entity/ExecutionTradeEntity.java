package com.dileephl.marketscanner.entity;

import com.dileephl.marketscanner.dto.BrokerTrade;
import com.dileephl.marketscanner.model.OrderSide;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "execution_trade")
public class ExecutionTradeEntity {

    @Id private UUID id;

    @Column(name = "trade_id", nullable = false, unique = true, length = 64)
    private String tradeId;

    @Column(name = "order_id", nullable = false, length = 64)
    private String orderId;

    @Column(nullable = false, length = 64)
    private String symbol;

    @Column(nullable = false, length = 8)
    private String side;

    @Column(nullable = false)
    private long quantity;

    @Column(name = "average_price", nullable = false, precision = 19, scale = 4)
    private BigDecimal averagePrice;

    @Column(name = "fill_timestamp", nullable = false)
    private OffsetDateTime fillTimestamp;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    protected ExecutionTradeEntity() {}

    public static ExecutionTradeEntity from(BrokerTrade trade) {
        ExecutionTradeEntity entity = new ExecutionTradeEntity();
        entity.id = UUID.randomUUID();
        entity.tradeId = trade.tradeId();
        entity.orderId = trade.orderId();
        entity.symbol = trade.symbol() == null ? "" : trade.symbol();
        entity.side = trade.side() == null ? "" : trade.side().name();
        entity.quantity = trade.quantity();
        entity.averagePrice = trade.averagePrice();
        entity.fillTimestamp = trade.fillTimestamp();
        entity.createdAt = OffsetDateTime.now();
        return entity;
    }

    public void apply(BrokerTrade trade) {
        orderId = trade.orderId();
        symbol = trade.symbol() == null ? symbol : trade.symbol();
        side = trade.side() == null ? side : trade.side().name();
        quantity = trade.quantity();
        averagePrice = trade.averagePrice();
        fillTimestamp = trade.fillTimestamp();
    }

    public String tradeId() {
        return tradeId;
    }

    public String orderId() {
        return orderId;
    }

    public String symbol() {
        return symbol;
    }

    public OrderSide side() {
        return side == null || side.isBlank() ? null : OrderSide.valueOf(side);
    }

    public long quantity() {
        return quantity;
    }

    public BigDecimal averagePrice() {
        return averagePrice;
    }

    public OffsetDateTime fillTimestamp() {
        return fillTimestamp;
    }

    public BrokerTrade view() {
        return new BrokerTrade(
                tradeId, orderId, symbol, side(), quantity, averagePrice, fillTimestamp);
    }
}
