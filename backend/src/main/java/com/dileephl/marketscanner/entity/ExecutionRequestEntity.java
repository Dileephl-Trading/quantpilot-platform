package com.dileephl.marketscanner.entity;

import com.dileephl.marketscanner.dto.BrokerOrderRequest;
import com.dileephl.marketscanner.dto.BrokerOrderResponse;
import com.dileephl.marketscanner.dto.ExecutionOrderHistoryView;
import com.dileephl.marketscanner.dto.ExecutionOrderView;
import com.dileephl.marketscanner.model.BrokerOrderStatus;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.util.BrokerOrderFingerprint;
import com.dileephl.marketscanner.util.ExecutionPnlCalculator;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "execution_request")
public class ExecutionRequestEntity {

    @Id private UUID id;

    @Column(name = "idempotency_key", nullable = false, unique = true, length = 128)
    private String idempotencyKey;

    @Column(length = 64)
    private String orderId;

    @Column(length = 20)
    private String brokerTag;

    private OffsetDateTime submissionAlertedAt;

    @Column(nullable = false, length = 64)
    private String symbol;

    @Column(nullable = false, length = 8)
    private String side;

    @Column(nullable = false)
    private long quantity;

    @Column(nullable = false)
    private String status;

    private long filledQuantity;

    @Column(precision = 19, scale = 4)
    private BigDecimal averagePrice;

    @Column(length = 16)
    private String orderType;

    @Column(precision = 19, scale = 4)
    private BigDecimal price;

    @Column(precision = 19, scale = 4)
    private BigDecimal triggerPrice;

    @Column(precision = 19, scale = 4)
    private BigDecimal stopPrice;

    @Column(length = 64)
    private String requestFingerprint;

    @Column(length = 16)
    private String product;

    @Column(length = 16)
    private String exchange;

    @Column(length = 16)
    private String validity;

    @Column(nullable = false)
    private boolean protective;

    @Column(name = "exit_role", nullable = false, length = 16)
    private String exitRole;

    @Column(length = 64)
    private String parentOrderId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String message;

    @Column(columnDefinition = "TEXT")
    private String protectionIncident;

    @Column(nullable = false)
    private OffsetDateTime createdAt;

    @Column(nullable = false)
    private OffsetDateTime updatedAt;

    @Column(name = "exit_average_price", precision = 19, scale = 4)
    private BigDecimal exitAveragePrice;

    @Column(name = "exit_filled_quantity", nullable = false)
    private long exitFilledQuantity;

    @Column(name = "realised_pnl", precision = 19, scale = 4)
    private BigDecimal realisedPnl;

    @Column(name = "broker_realised_pnl", precision = 19, scale = 4)
    private BigDecimal brokerRealisedPnl;

    @Column(name = "pnl_source", length = 32)
    private String pnlSource;

    @Column(name = "exit_completed_at")
    private OffsetDateTime exitCompletedAt;

    @Column(name = "pnl_updated_at")
    private OffsetDateTime pnlUpdatedAt;

    protected ExecutionRequestEntity() {}

    public static ExecutionRequestEntity from(
            String key, BrokerOrderRequest request, BrokerOrderResponse response) {
        ExecutionRequestEntity e = new ExecutionRequestEntity();
        e.id = UUID.randomUUID();
        e.idempotencyKey = key;
        e.orderId = response.orderId();
        e.symbol = response.symbol() == null ? "" : response.symbol();
        e.side = response.side() == null ? "" : response.side().name();
        e.quantity = response.quantity();
        e.status = response.status().name();
        e.filledQuantity = response.filledQuantity();
        e.averagePrice = response.averagePrice();
        e.orderType = request.orderType();
        e.price = request.price();
        e.triggerPrice = request.triggerPrice();
        e.stopPrice = request.stopPrice();
        e.requestFingerprint = BrokerOrderFingerprint.of(request);
        e.product = request.product();
        e.exchange = request.exchange();
        e.validity = request.validity();
        e.protective = false;
        e.exitRole = "ENTRY";
        e.parentOrderId = null;
        e.message = response.message() == null ? "" : response.message();
        e.createdAt = response.observedAt();
        e.updatedAt = response.observedAt();
        return e;
    }

    public static ExecutionRequestEntity fromProtective(
            String key,
            BrokerOrderRequest request,
            BrokerOrderResponse response,
            String parentOrderId) {
        ExecutionRequestEntity entity = from(key, request, response);
        entity.protective = true;
        entity.exitRole = "STOP";
        entity.parentOrderId = parentOrderId;
        return entity;
    }

    public static ExecutionRequestEntity fromTarget(
            String key,
            BrokerOrderRequest request,
            BrokerOrderResponse response,
            String parentOrderId) {
        ExecutionRequestEntity entity = from(key, request, response);
        entity.protective = true;
        entity.exitRole = "TARGET";
        entity.parentOrderId = parentOrderId;
        return entity;
    }

    public static ExecutionRequestEntity fromSquareOff(
            String key, BrokerOrderRequest request, BrokerOrderResponse response) {
        ExecutionRequestEntity entity = from(key, request, response);
        entity.protective = true;
        entity.exitRole = "SQUARE_OFF";
        return entity;
    }

    public void assignBrokerTag(String tag) {
        brokerTag = tag;
    }

    public String brokerTag() {
        return brokerTag;
    }

    public boolean awaitingBrokerOrder() {
        return orderId == null && BrokerOrderStatus.UNKNOWN.name().equals(status);
    }

    public boolean markSubmissionOverdue(OffsetDateTime now) {
        if (!awaitingBrokerOrder()
                || submissionAlertedAt != null
                || createdAt.isAfter(now.minusSeconds(30))) return false;
        submissionAlertedAt = now;
        return true;
    }

    public void confirmSubmission(BrokerOrderResponse response) {
        orderId = response.orderId();
        apply(response);
    }

    public void apply(BrokerOrderResponse response) {
        status = response.status().name();
        filledQuantity = response.filledQuantity();
        averagePrice = response.averagePrice();
        if (response.symbol() != null) symbol = response.symbol();
        if (response.side() != null) side = response.side().name();
        if (response.quantity() > 0) quantity = response.quantity();
        message = response.message() == null ? "" : response.message();
        updatedAt = response.observedAt();
    }

    public String orderId() {
        return orderId;
    }

    public String symbol() {
        return symbol;
    }

    public String side() {
        return side;
    }

    public String status() {
        return status;
    }

    public boolean protective() {
        return protective;
    }

    public boolean automatedEntry() {
        return !protective
                && idempotencyKey != null
                && idempotencyKey.startsWith("AUTO-")
                && (idempotencyKey.endsWith("-WATCH_LONG")
                        || idempotencyKey.endsWith("-WATCH_SHORT"));
    }

    public String exitRole() {
        return exitRole == null ? (protective ? "STOP" : "ENTRY") : exitRole;
    }

    public String parentOrderId() {
        return parentOrderId;
    }

    public long quantity() {
        return quantity;
    }

    public long filledQuantity() {
        return filledQuantity;
    }

    public BigDecimal stopPrice() {
        return stopPrice;
    }

    public BigDecimal price() {
        return price;
    }

    public String orderType() {
        return orderType;
    }

    public String product() {
        return product;
    }

    public String exchange() {
        return exchange;
    }

    public String validity() {
        return validity;
    }

    public OffsetDateTime updatedAt() {
        return updatedAt;
    }

    public OffsetDateTime createdAt() {
        return createdAt;
    }

    public BigDecimal averagePrice() {
        return averagePrice;
    }

    public BigDecimal triggerPrice() {
        return triggerPrice;
    }

    public BigDecimal exitAveragePrice() {
        return exitAveragePrice;
    }

    public long exitFilledQuantity() {
        return exitFilledQuantity;
    }

    public BigDecimal realisedPnl() {
        return realisedPnl;
    }

    public BigDecimal brokerRealisedPnl() {
        return brokerRealisedPnl;
    }

    public String pnlSource() {
        return pnlSource;
    }

    public OffsetDateTime exitCompletedAt() {
        return exitCompletedAt;
    }

    public void updateOutcome(
            ExecutionPnlCalculator.Result result,
            BigDecimal brokerPnl,
            String source,
            OffsetDateTime observedAt) {
        if (result != null) {
            exitFilledQuantity = result.matchedQuantity();
            exitAveragePrice = result.exitAveragePrice();
            realisedPnl = result.realisedPnl();
            exitCompletedAt = result.completedAt();
        }
        brokerRealisedPnl = brokerPnl;
        pnlSource = source;
        pnlUpdatedAt = observedAt;
        updatedAt = observedAt;
    }

    public ExecutionOrderView view() {
        return new ExecutionOrderView(
                orderId,
                symbol,
                side,
                quantity,
                filledQuantity,
                averagePrice,
                status,
                orderType,
                price,
                triggerPrice,
                stopPrice,
                protective,
                exitRole(),
                parentOrderId,
                product,
                exchange,
                validity,
                message,
                createdAt,
                updatedAt,
                exitAveragePrice,
                exitFilledQuantity,
                realisedPnl,
                brokerRealisedPnl,
                pnlSource,
                exitCompletedAt);
    }

    public ExecutionOrderHistoryView history(
            ExecutionRequestEntity stop, ExecutionRequestEntity target) {
        return new ExecutionOrderHistoryView(
                orderId,
                symbol,
                side,
                quantity,
                filledQuantity,
                status,
                orderType,
                price,
                averagePrice,
                stop == null ? null : stop.orderId(),
                stop == null ? null : stop.status(),
                stop == null ? null : stop.exitMessage(),
                protectionIncident,
                stop == null ? 0 : stop.filledQuantity(),
                stop == null ? null : stop.triggerPrice(),
                stop == null ? null : stop.averagePrice(),
                target == null ? null : target.orderId(),
                target == null ? null : target.status(),
                target == null ? 0 : target.filledQuantity(),
                target == null ? null : target.price(),
                target == null ? null : target.averagePrice(),
                exitFilledQuantity,
                filledQuantity <= 0
                        ? "Not filled"
                        : exitFilledQuantity >= filledQuantity
                                ? "Exited"
                                : exitFilledQuantity > 0 ? "Partially exited" : "Exit unconfirmed",
                switch (pnlSource == null ? "" : pnlSource) {
                    case "EXTERNAL_EXIT_FILLS" -> "External Kite exit";
                    case "SQUARE_OFF_FILLS" -> "Session square-off";
                    case "MIXED_EXIT_FILLS" -> "Multiple exit sources";
                    case "TRADE_FILLS", "BROKER_POSITION" -> "Linked exit";
                    default -> null;
                },
                exitAveragePrice,
                realisedPnl,
                brokerRealisedPnl,
                pnlSource,
                exitCompletedAt,
                message,
                createdAt,
                updatedAt);
    }

    public boolean updateProtectionIncident(String incident) {
        if (Objects.equals(protectionIncident, incident)) return false;
        protectionIncident = incident;
        return true;
    }

    public boolean hasProtectionIncident() {
        return protectionIncident != null;
    }

    private String exitMessage() {
        if (message != null && !message.isBlank()) return message;
        if ("CANCELLED".equals(status) || "REJECTED".equals(status)) {
            return "Broker did not provide a reason";
        }
        return null;
    }

    public boolean matches(BrokerOrderRequest request) {
        return requestFingerprint == null
                || requestFingerprint.equals(BrokerOrderFingerprint.of(request));
    }

    public BrokerOrderResponse response() {
        return new BrokerOrderResponse(
                orderId,
                symbol.isBlank() ? null : symbol,
                side.isBlank() ? null : OrderSide.valueOf(side),
                quantity,
                filledQuantity,
                averagePrice,
                BrokerOrderStatus.valueOf(status),
                message,
                createdAt);
    }
}
