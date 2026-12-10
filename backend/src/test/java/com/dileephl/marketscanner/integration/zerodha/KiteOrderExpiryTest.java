package com.dileephl.marketscanner.integration.zerodha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.dto.BrokerOrderRequest;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.zerodha.KiteAuthService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

class KiteOrderExpiryTest {

    @Test
    void sendsMinutesValidityToKiteOnlyForTtlOrders() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/orders/regular",
                exchange -> {
                    try (exchange) {
                        requests.add(
                                new String(
                                        exchange.getRequestBody().readAllBytes(),
                                        StandardCharsets.UTF_8));
                        byte[] response =
                                """
                                {"status":"success","data":{"order_id":"100"}}
                                """
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, response.length);
                        exchange.getResponseBody().write(response);
                    }
                });
        server.start();
        try {
            var kite = new KiteConnectProperties();
            kite.setApiBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            kite.setOrderRoutingEnabled(true);
            kite.setApiKey("test-key");
            var auth = mock(KiteAuthService.class);
            when(auth.currentAccessToken()).thenReturn("test-token");
            var provider = new KiteOrderExecutionProvider(kite, auth, new ObjectMapper());

            provider.place(
                    new BrokerOrderRequest(
                            "MPHASIS",
                            OrderSide.BUY,
                            1,
                            "LIMIT",
                            new BigDecimal("2505.20"),
                            null,
                            "MIS",
                            "NSE",
                            "TTL",
                            new BigDecimal("2497"),
                            2));
            provider.place(
                    new BrokerOrderRequest(
                            "MPHASIS",
                            OrderSide.SELL,
                            1,
                            "SL-M",
                            null,
                            new BigDecimal("2497"),
                            "MIS",
                            "NSE",
                            "DAY",
                            new BigDecimal("2497")));

            assertEquals(2, requests.size());
            assertTrue(requests.getFirst().contains("validity=TTL&validity_ttl=2"));
            assertTrue(requests.getLast().contains("validity=DAY"));
            assertFalse(requests.getLast().contains("validity_ttl"));
        } finally {
            server.stop(0);
        }
    }
}
