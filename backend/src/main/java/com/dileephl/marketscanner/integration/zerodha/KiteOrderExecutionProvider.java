package com.dileephl.marketscanner.integration.zerodha;

import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.dto.BrokerDayPosition;
import com.dileephl.marketscanner.dto.BrokerOrderRequest;
import com.dileephl.marketscanner.dto.BrokerOrderResponse;
import com.dileephl.marketscanner.dto.BrokerPosition;
import com.dileephl.marketscanner.dto.BrokerTrade;
import com.dileephl.marketscanner.integration.execution.OrderExecutionProvider;
import com.dileephl.marketscanner.model.BrokerOrderStatus;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.zerodha.KiteAuthService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/** Kite order adapter. It is feature-gated and never called while routing is disabled. */
@Component
public class KiteOrderExecutionProvider implements OrderExecutionProvider {

    private static final Logger LOG = LoggerFactory.getLogger(KiteOrderExecutionProvider.class);
    private static final ZoneOffset INDIA = ZoneOffset.ofHoursMinutes(5, 30);
    private final KiteConnectProperties properties;
    private final KiteAuthService authService;
    private final ObjectMapper mapper;
    private final HttpClient client;
    private static final long READ_SPACING_NANOS = Duration.ofMillis(200).toNanos();
    private long lastReadNanos = System.nanoTime() - READ_SPACING_NANOS;
    private final AtomicReference<Instant> readRetryAt = new AtomicReference<>(Instant.EPOCH);

    @Autowired
    public KiteOrderExecutionProvider(
            KiteConnectProperties properties, KiteAuthService authService, ObjectMapper mapper) {
        this(properties, authService, mapper, HttpClient.newBuilder().build());
    }

    KiteOrderExecutionProvider(
            KiteConnectProperties properties,
            KiteAuthService authService,
            ObjectMapper mapper,
            HttpClient client) {
        this.properties = properties;
        this.authService = authService;
        this.mapper = mapper;
        this.client = client;
    }

    @Override
    public BrokerOrderResponse place(BrokerOrderRequest request) {
        return place(request, null);
    }

    public void validatePlacement(BrokerOrderRequest request) {
        requireRoutingEnabled();
        validate(request);
        authService.currentAccessToken();
    }

    public BrokerOrderResponse place(BrokerOrderRequest request, String tag) {
        validatePlacement(request);
        String body = form(request);
        if (tag != null) body += "&tag=" + encode(tag);
        JsonNode data = send("POST", "/orders/regular", body);
        String orderId = data.path("order_id").asText();
        if (orderId.isBlank()) throw new IllegalStateException("Kite did not return an order id");
        return new BrokerOrderResponse(
                orderId,
                request.symbol(),
                request.side(),
                request.quantity(),
                0,
                null,
                BrokerOrderStatus.PENDING,
                "Order submitted to Kite; confirmation is required",
                now());
    }

    public boolean hasWorkingOrders() {
        requireRoutingEnabled();
        JsonNode data = send("GET", "/orders", "");
        if (!data.isArray()) throw new IllegalStateException("Kite did not return an order book");
        for (JsonNode order : data) {
            String status = order.path("status").asText("");
            if (!List.of("COMPLETE", "CANCELLED", "REJECTED").contains(status)) return true;
        }
        return false;
    }

    public record OrderBookSnapshot(
            Map<String, BrokerOrderResponse> orders,
            Map<String, List<BrokerOrderResponse>> byTag) {}

    public OrderBookSnapshot orderBookSnapshot() {
        requireRoutingEnabled();
        JsonNode data = send("GET", "/orders", "");
        if (!data.isArray()) throw new IllegalStateException("Kite did not return an order book");
        Map<String, BrokerOrderResponse> orders = new HashMap<>();
        Map<String, List<BrokerOrderResponse>> tagged = new HashMap<>();
        for (JsonNode row : data) {
            String orderId = row.path("order_id").asText("");
            if (orderId.isBlank())
                throw new IllegalStateException("Kite returned an order without an id");
            BrokerOrderResponse order = fromKite(row, orderId);
            orders.put(orderId, order);
            String tag = row.path("tag").asText();
            if (!tag.isBlank())
                tagged.computeIfAbsent(tag, ignored -> new ArrayList<>()).add(order);
        }
        return new OrderBookSnapshot(orders, tagged);
    }

    @Override
    public BrokerOrderResponse status(String orderId) {
        requireRoutingEnabled();
        if (orderId == null || orderId.isBlank())
            throw new IllegalArgumentException("Order id is required");
        JsonNode data = send("GET", "/orders/" + encode(orderId), "");
        JsonNode latest = data.isArray() && !data.isEmpty() ? data.get(data.size() - 1) : data;
        return fromKite(latest, orderId);
    }

    @Override
    public BrokerOrderResponse cancel(String orderId) {
        requireRoutingEnabled();
        if (orderId == null || orderId.isBlank())
            throw new IllegalArgumentException("Order id is required");
        JsonNode data = send("DELETE", "/orders/regular/" + encode(orderId), "");
        return new BrokerOrderResponse(
                data.path("order_id").asText(orderId),
                null,
                null,
                0,
                0,
                null,
                BrokerOrderStatus.CANCELLED,
                "Cancellation request submitted to Kite",
                now());
    }

    @Override
    public BrokerOrderResponse modify(String orderId, BrokerOrderRequest request) {
        requireRoutingEnabled();
        if (orderId == null || orderId.isBlank())
            throw new IllegalArgumentException("Order id is required");
        validate(request);
        JsonNode data = send("PUT", "/orders/regular/" + encode(orderId), form(request));
        return new BrokerOrderResponse(
                data.path("order_id").asText(orderId),
                request.symbol(),
                request.side(),
                request.quantity(),
                0,
                null,
                BrokerOrderStatus.PENDING,
                "Modification request submitted to Kite",
                now());
    }

    @Override
    public List<BrokerOrderResponse> cancelOpenOrders() {
        requireRoutingEnabled();
        JsonNode data = send("GET", "/orders", "");
        List<BrokerOrderResponse> cancelled = new ArrayList<>();
        if (data.isArray()) {
            for (JsonNode row : data) {
                String status = row.path("status").asText("").toUpperCase();
                if ("OPEN".equals(status) || "TRIGGER PENDING".equals(status)) {
                    String orderId = row.path("order_id").asText();
                    if (!orderId.isBlank()) cancelled.add(cancel(orderId));
                }
            }
        }
        return List.copyOf(cancelled);
    }

    @Override
    public List<BrokerPosition> positions() {
        requireRoutingEnabled();
        JsonNode data = send("GET", "/portfolio/positions", "");
        JsonNode net = data.path("net");
        if (!net.isArray()) throw new IllegalStateException("Kite did not return net positions");
        List<BrokerPosition> positions = new ArrayList<>();
        for (JsonNode row : net) {
            long quantity = portfolioQuantity(row, "quantity");
            if (quantity == 0) continue;
            positions.add(
                    new BrokerPosition(
                            portfolioField(row, "tradingsymbol"),
                            portfolioField(row, "exchange"),
                            portfolioField(row, "product"),
                            quantity,
                            decimalOrNull(row.path("average_price"))));
        }
        return List.copyOf(positions);
    }

    public Set<String> holdingSymbols() {
        requireRoutingEnabled();
        JsonNode data = send("GET", "/portfolio/holdings", "");
        if (!data.isArray()) throw new IllegalStateException("Kite did not return holdings");
        Set<String> symbols = new HashSet<>();
        for (JsonNode row : data) {
            long settled = portfolioQuantity(row, "quantity");
            long unsettled = portfolioQuantity(row, "t1_quantity");
            if (settled != 0 || unsettled != 0) symbols.add(portfolioField(row, "tradingsymbol"));
        }
        return Set.copyOf(symbols);
    }

    private long portfolioQuantity(JsonNode row, String field) {
        JsonNode value = row.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong())
            throw new IllegalStateException("Kite returned an invalid portfolio " + field);
        return value.longValue();
    }

    private String portfolioField(JsonNode row, String field) {
        String value = row.path(field).asText("");
        if (value.isBlank())
            throw new IllegalStateException("Kite returned a portfolio row without " + field);
        return value;
    }

    @Override
    public List<BrokerTrade> trades(String orderId) {
        requireRoutingEnabled();
        if (orderId == null || orderId.isBlank()) return List.of();
        JsonNode data = send("GET", "/orders/" + encode(orderId) + "/trades", "");
        if (!data.isArray()) return List.of();
        List<BrokerTrade> trades = new ArrayList<>();
        for (JsonNode row : data) {
            String tradeId = row.path("trade_id").asText("");
            long quantity = row.path("quantity").asLong(0);
            BigDecimal price = decimalOrNull(row.path("average_price"));
            if (tradeId.isBlank() || quantity <= 0 || price == null || price.signum() <= 0)
                continue;
            OrderSide side =
                    "BUY".equalsIgnoreCase(row.path("transaction_type").asText())
                            ? OrderSide.BUY
                            : OrderSide.SELL;
            trades.add(
                    new BrokerTrade(
                            tradeId,
                            row.path("order_id").asText(orderId),
                            row.path("tradingsymbol").asText(""),
                            side,
                            quantity,
                            price,
                            parseTimestamp(row.path("fill_timestamp").asText(null))));
        }
        return List.copyOf(trades);
    }

    public record SessionTrade(String exchange, String product, BrokerTrade fill) {}

    public List<SessionTrade> sessionTrades() {
        requireRoutingEnabled();
        JsonNode data = send("GET", "/trades", "");
        if (!data.isArray()) throw new IllegalStateException("Kite did not return a trade book");
        List<SessionTrade> result = new ArrayList<>();
        for (JsonNode row : data) {
            String tradeId = row.path("trade_id").asText();
            String orderId = row.path("order_id").asText();
            String symbol = row.path("tradingsymbol").asText();
            String exchange = row.path("exchange").asText();
            String product = row.path("product").asText();
            String side = row.path("transaction_type").asText();
            String timestamp = row.path("fill_timestamp").asText();
            long quantity = row.path("quantity").asLong(0);
            BigDecimal price = decimalOrNull(row.path("average_price"));
            if (tradeId.isBlank()
                    || orderId.isBlank()
                    || symbol.isBlank()
                    || exchange.isBlank()
                    || product.isBlank()
                    || timestamp.isBlank()
                    || !List.of("BUY", "SELL").contains(side)
                    || quantity <= 0
                    || price == null
                    || price.signum() <= 0) {
                throw new IllegalStateException("Kite trade book contained an invalid fill");
            }
            result.add(
                    new SessionTrade(
                            exchange,
                            product,
                            new BrokerTrade(
                                    tradeId,
                                    orderId,
                                    symbol,
                                    OrderSide.valueOf(side),
                                    quantity,
                                    price,
                                    parseTimestamp(timestamp, null))));
        }
        return List.copyOf(result);
    }

    @Override
    public List<BrokerDayPosition> dayPositions() {
        requireRoutingEnabled();
        JsonNode data = send("GET", "/portfolio/positions", "");
        JsonNode day = data.path("day");
        if (!day.isArray()) return List.of();
        List<BrokerDayPosition> positions = new ArrayList<>();
        for (JsonNode row : day) {
            String symbol = row.path("tradingsymbol").asText("");
            if (symbol.isBlank()) continue;
            positions.add(
                    new BrokerDayPosition(
                            symbol,
                            row.path("exchange").asText("NSE"),
                            row.path("product").asText("MIS"),
                            row.path("quantity").asLong(0),
                            row.path("buy_quantity").asLong(0),
                            decimalOrNull(row.path("buy_price")),
                            row.path("sell_quantity").asLong(0),
                            decimalOrNull(row.path("sell_price")),
                            decimalOrNull(row.path("realised")),
                            decimalOrNull(row.path("unrealised")),
                            decimalOrNull(row.path("pnl"))));
        }
        return List.copyOf(positions);
    }

    private BrokerOrderResponse fromKite(JsonNode row, String orderId) {
        String status = row.path("status").asText("").toUpperCase();
        long filledQuantity = row.path("filled_quantity").asLong(0);
        BrokerOrderStatus mapped =
                switch (status) {
                    case "OPEN", "TRIGGER PENDING" ->
                            filledQuantity > 0
                                    ? BrokerOrderStatus.PARTIALLY_FILLED
                                    : BrokerOrderStatus.OPEN;
                    case "COMPLETE" -> BrokerOrderStatus.COMPLETE;
                    case "CANCELLED" -> BrokerOrderStatus.CANCELLED;
                    case "REJECTED" -> BrokerOrderStatus.REJECTED;
                    default -> BrokerOrderStatus.UNKNOWN;
                };
        OrderSide side =
                "BUY".equalsIgnoreCase(row.path("transaction_type").asText())
                        ? OrderSide.BUY
                        : OrderSide.SELL;
        return new BrokerOrderResponse(
                orderId,
                row.path("tradingsymbol").asText(null),
                side,
                row.path("quantity").asLong(0),
                filledQuantity,
                decimalOrNull(row.path("average_price")),
                mapped,
                brokerStatusMessage(row),
                now());
    }

    private String brokerStatusMessage(JsonNode row) {
        String message = row.path("status_message").asText("");
        return message.isBlank() ? row.path("status_message_raw").asText(null) : message;
    }

    public static final class PlacementRejectedException extends IllegalStateException {
        private PlacementRejectedException(String message) {
            super(message);
        }
    }

    public static final class ReadRateLimitedException extends IllegalStateException {
        private ReadRateLimitedException(Instant retryAt) {
            super(
                    "Kite order API read rate limited (HTTP 429); retry after "
                            + retryAt.atOffset(ZoneOffset.ofHoursMinutes(5, 30)));
        }
    }

    private Instant readRetryAt(HttpResponse<?> response) {
        Instant now = Instant.now();
        String retryAfter = response.headers().firstValue("Retry-After").orElse("");
        Instant fallback = now.plusSeconds(5);
        try {
            Instant retry =
                    retryAfter.matches("[0-9]{1,10}")
                            ? now.plusSeconds(Long.parseLong(retryAfter))
                            : ZonedDateTime.parse(retryAfter, DateTimeFormatter.RFC_1123_DATE_TIME)
                                    .toInstant();
            return retry.isAfter(fallback) ? retry : fallback;
        } catch (DateTimeParseException ignored) {
            return fallback;
        }
    }

    private synchronized void paceRead() throws InterruptedException {
        Instant retryAt = readRetryAt.get();
        if (Instant.now().isBefore(retryAt)) throw new ReadRateLimitedException(retryAt);
        long remaining = READ_SPACING_NANOS - (System.nanoTime() - lastReadNanos);
        if (remaining > 0) Thread.sleep(Duration.ofNanos(remaining));
        retryAt = readRetryAt.get();
        if (Instant.now().isBefore(retryAt)) throw new ReadRateLimitedException(retryAt);
        lastReadNanos = System.nanoTime();
    }

    private JsonNode send(String method, String path, String body) {
        boolean read = "GET".equals(method);
        HttpRequest.Builder builder =
                HttpRequest.newBuilder(URI.create(properties.getApiBaseUrl() + path))
                        .header("X-Kite-Version", "3")
                        .header(
                                "Authorization",
                                "token "
                                        + properties.getApiKey()
                                        + ":"
                                        + authService.currentAccessToken())
                        .header("Accept", "application/json")
                        .timeout(Duration.ofSeconds(10));
        if (method.equals("POST"))
            builder.header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
        else if (method.equals("PUT"))
            builder.header("Content-Type", "application/x-www-form-urlencoded")
                    .PUT(HttpRequest.BodyPublishers.ofString(body));
        else if (method.equals("DELETE")) builder.DELETE();
        else builder.GET();
        try {
            if (read) paceRead();
            HttpResponse<String> response =
                    client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (read && response.statusCode() == 429) {
                Instant serverRetryAt = readRetryAt(response);
                Instant blockedUntil =
                        readRetryAt.accumulateAndGet(
                                serverRetryAt,
                                (current, next) -> current.isAfter(next) ? current : next);
                LOG.warn("Kite throttled GET {}; broker reads paused until {}", path, blockedUntil);
                throw new ReadRateLimitedException(blockedUntil);
            }
            JsonNode root = mapper.readTree(response.body());
            String message = root.path("message").asText("");
            if (response.statusCode() == 403
                    && message.toLowerCase()
                            .matches(".*(token|session|authentication|authori[sz]).*")) {
                authService.markInvalid();
            }
            if ("POST".equals(method)
                    && "/orders/regular".equals(path)
                    && "error".equals(root.path("status").asText())
                    && ((response.statusCode() == 400
                                    && "InputException".equals(root.path("error_type").asText()))
                            || (response.statusCode() == 403
                                    && "TokenException"
                                            .equals(root.path("error_type").asText())))) {
                throw new PlacementRejectedException(message);
            }
            if (response.statusCode() < 200
                    || response.statusCode() >= 300
                    || !"success".equalsIgnoreCase(root.path("status").asText())) {
                throw new IllegalStateException(
                        "Kite order API failed with HTTP "
                                + response.statusCode()
                                + ": "
                                + root.path("message").asText("unknown error"));
            }
            return root.path("data");
        } catch (IOException error) {
            throw new IllegalStateException("Unable to call Kite order API", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Kite order API was interrupted", error);
        }
    }

    private String form(BrokerOrderRequest request) {
        List<String> fields = new ArrayList<>();
        add(fields, "exchange", defaultValue(request.exchange(), "NSE"));
        add(fields, "tradingsymbol", request.symbol());
        add(fields, "transaction_type", request.side().name());
        add(fields, "order_type", defaultValue(request.orderType(), "LIMIT"));
        add(fields, "quantity", Long.toString(request.quantity()));
        add(fields, "product", defaultValue(request.product(), "MIS"));
        String validity = defaultValue(request.validity(), "DAY").toUpperCase(Locale.ROOT);
        add(fields, "validity", validity);
        if ("TTL".equals(validity)) {
            add(fields, "validity_ttl", request.validityTtlMinutes().toString());
        }
        String orderType = defaultValue(request.orderType(), "LIMIT").toUpperCase();
        if (("LIMIT".equals(orderType) || "SL".equals(orderType)) && request.price() != null) {
            add(fields, "price", request.price().toPlainString());
        }
        if (request.triggerPrice() != null)
            add(fields, "trigger_price", request.triggerPrice().toPlainString());
        if ("MARKET".equals(orderType) || "SL-M".equals(orderType)) {
            add(fields, "market_protection", "-1");
        }
        return String.join("&", fields);
    }

    private void add(List<String> f, String key, String value) {
        f.add(encode(key) + "=" + encode(value));
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private String defaultValue(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private BigDecimal decimalOrNull(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull() ? null : node.decimalValue();
    }

    private OffsetDateTime parseTimestamp(String value) {
        return parseTimestamp(value, now());
    }

    private OffsetDateTime parseTimestamp(String value, OffsetDateTime fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return OffsetDateTime.parse(value).withOffsetSameInstant(INDIA);
        } catch (DateTimeParseException ignored) {
        }
        for (DateTimeFormatter formatter :
                List.of(
                        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
                        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS"))) {
            try {
                return LocalDateTime.parse(value, formatter).atOffset(INDIA);
            } catch (DateTimeParseException ignored) {
            }
        }
        if (fallback == null)
            throw new IllegalStateException("Kite returned an invalid fill timestamp");
        return fallback;
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(INDIA);
    }

    private void requireRoutingEnabled() {
        if (!properties.isOrderRoutingEnabled())
            throw new IllegalStateException("Kite order routing is disabled by configuration");
    }

    private void validate(BrokerOrderRequest r) {
        if (r == null
                || r.symbol() == null
                || r.symbol().isBlank()
                || r.side() == null
                || r.quantity() <= 0)
            throw new IllegalArgumentException("Symbol, side and positive quantity are required");
        String orderType = r.orderType() == null ? "" : r.orderType().trim().toUpperCase();
        if (!List.of("MARKET", "LIMIT", "SL", "SL-M").contains(orderType))
            throw new IllegalArgumentException("Unsupported order type");
        boolean usesTtl = "TTL".equalsIgnoreCase(defaultValue(r.validity(), "DAY"));
        Integer validityMinutes = r.validityTtlMinutes();
        if (usesTtl && (validityMinutes == null || validityMinutes <= 0))
            throw new IllegalArgumentException("TTL orders require a positive validity in minutes");
        if (!usesTtl && validityMinutes != null)
            throw new IllegalArgumentException("Validity in minutes requires TTL");
        if (("LIMIT".equals(orderType) || "SL".equals(orderType))
                && (r.price() == null || r.price().signum() <= 0)) {
            throw new IllegalArgumentException("A positive price is required for this order type");
        }
        if (("SL".equals(orderType) || "SL-M".equals(orderType))
                && (r.triggerPrice() == null || r.triggerPrice().signum() <= 0)) {
            throw new IllegalArgumentException(
                    "A positive trigger price is required for this order type");
        }
    }
}
