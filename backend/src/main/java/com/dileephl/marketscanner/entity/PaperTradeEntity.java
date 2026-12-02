package com.dileephl.marketscanner.entity;

import com.dileephl.marketscanner.model.ExitReason;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.model.TradeStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity(name = "paper_trade")
@Table(name = "paper_trade")
public class PaperTradeEntity {

    @Id private UUID id;

    @Version private long version;

    @Column(nullable = false, length = 32)
    private String symbol;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private OrderSide side;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private TradeStatus status;

    @Column(nullable = false)
    private LocalDate tradeDate;

    @Column(nullable = false)
    private OffsetDateTime createdAt;

    private OffsetDateTime filledAt;
    private OffsetDateTime closedAt;
    private OffsetDateTime cancelledAt;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal intendedEntryPrice;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal stopPrice;

    @Column(nullable = false)
    private long intendedQuantity;

    @Column(precision = 19, scale = 4)
    private BigDecimal actualEntryPrice;

    /**
     * Positive values indicate adverse entry slippage; negative values indicate price improvement.
     */
    @Column(precision = 19, scale = 4)
    private BigDecimal slippageAmount;

    @Column(precision = 19, scale = 4)
    private BigDecimal slippagePerUnit;

    private Long filledQuantity;

    @Column(precision = 19, scale = 4)
    private BigDecimal actualExitPrice;

    @Column(precision = 19, scale = 4)
    private BigDecimal grossPnl;

    @Column(precision = 19, scale = 4)
    private BigDecimal brokerage;

    @Column(precision = 19, scale = 4)
    private BigDecimal netPnl;

    @Enumerated(EnumType.STRING)
    private ExitReason exitReason;

    @Column(length = 80)
    private String strategy;

    @Column(length = 500)
    private String notes;

    protected PaperTradeEntity() {}

    public static PaperTradeEntity intended(
            UUID id,
            String symbol,
            OrderSide side,
            BigDecimal intendedEntryPrice,
            BigDecimal stopPrice,
            long intendedQuantity,
            LocalDate tradeDate,
            OffsetDateTime createdAt,
            String strategy,
            String notes) {
        PaperTradeEntity trade = new PaperTradeEntity();
        trade.id = id;
        trade.symbol = symbol;
        trade.side = side;
        trade.status = TradeStatus.INTENDED;
        trade.tradeDate = tradeDate;
        trade.createdAt = createdAt;
        trade.intendedEntryPrice = intendedEntryPrice;
        trade.stopPrice = stopPrice;
        trade.intendedQuantity = intendedQuantity;
        trade.strategy = strategy;
        trade.notes = notes;
        return trade;
    }

    public void recordFill(BigDecimal entryPrice, long quantity, OffsetDateTime at) {
        if (status != TradeStatus.INTENDED)
            throw new IllegalStateException("Only an intended trade can be marked filled");
        actualEntryPrice = entryPrice;
        slippagePerUnit =
                side == OrderSide.BUY
                        ? entryPrice.subtract(intendedEntryPrice)
                        : intendedEntryPrice.subtract(entryPrice);
        slippageAmount = slippagePerUnit.multiply(BigDecimal.valueOf(quantity));
        filledQuantity = quantity;
        filledAt = at;
        status = TradeStatus.OPEN;
    }

    public void recordExit(
            BigDecimal exitPrice, BigDecimal charges, ExitReason reason, OffsetDateTime at) {
        if (status != TradeStatus.OPEN)
            throw new IllegalStateException("Only an open trade can be closed");
        actualExitPrice = exitPrice;
        brokerage = charges;
        exitReason = reason;
        closedAt = at;
        BigDecimal priceMove =
                side == OrderSide.BUY
                        ? exitPrice.subtract(actualEntryPrice)
                        : actualEntryPrice.subtract(exitPrice);
        grossPnl = priceMove.multiply(BigDecimal.valueOf(filledQuantity));
        netPnl = grossPnl.subtract(charges);
        status = TradeStatus.CLOSED;
    }

    public void cancel(OffsetDateTime at) {
        if (status != TradeStatus.INTENDED)
            throw new IllegalStateException("Only an intended trade can be cancelled");
        cancelledAt = at;
        status = TradeStatus.CANCELLED;
    }

    public UUID id() {
        return id;
    }

    public String symbol() {
        return symbol;
    }

    public OrderSide side() {
        return side;
    }

    public TradeStatus status() {
        return status;
    }

    public LocalDate tradeDate() {
        return tradeDate;
    }

    public OffsetDateTime createdAt() {
        return createdAt;
    }

    public OffsetDateTime filledAt() {
        return filledAt;
    }

    public OffsetDateTime closedAt() {
        return closedAt;
    }

    public OffsetDateTime cancelledAt() {
        return cancelledAt;
    }

    public BigDecimal intendedEntryPrice() {
        return intendedEntryPrice;
    }

    public BigDecimal stopPrice() {
        return stopPrice;
    }

    public long intendedQuantity() {
        return intendedQuantity;
    }

    public BigDecimal actualEntryPrice() {
        return actualEntryPrice;
    }

    public BigDecimal slippageAmount() {
        return slippageAmount;
    }

    public BigDecimal slippagePerUnit() {
        return slippagePerUnit;
    }

    public Long filledQuantity() {
        return filledQuantity;
    }

    public BigDecimal actualExitPrice() {
        return actualExitPrice;
    }

    public BigDecimal grossPnl() {
        return grossPnl;
    }

    public BigDecimal brokerage() {
        return brokerage;
    }

    public BigDecimal netPnl() {
        return netPnl;
    }

    public ExitReason exitReason() {
        return exitReason;
    }

    public String strategy() {
        return strategy;
    }

    public String notes() {
        return notes;
    }
}
