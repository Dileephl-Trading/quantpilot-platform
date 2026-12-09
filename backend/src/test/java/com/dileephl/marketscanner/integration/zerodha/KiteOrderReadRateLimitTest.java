package com.dileephl.marketscanner.integration.zerodha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.service.zerodha.KiteAuthService;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;

import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Set;

class KiteOrderReadRateLimitTest {

    @Test
    void includesSettledAndUnsettledHoldingsWhenCheckingForCarriedExposure() throws Exception {
        var provider =
                providerReturning(
                        """
                        {"status":"success","data":[
                          {"tradingsymbol":"INFY","quantity":1,"t1_quantity":0},
                          {"tradingsymbol":"KOTAKBANK","quantity":0,"t1_quantity":1},
                          {"tradingsymbol":"SBIN","quantity":0,"t1_quantity":0}
                        ]}
                        """);

        assertEquals(Set.of("INFY", "KOTAKBANK"), provider.holdingSymbols());
    }

    @Test
    void rejectsMalformedBrokerSnapshotsInsteadOfInterpretingThemAsFlat() throws Exception {
        var positions =
                providerReturning(
                        """
                        {"status":"success","data":{"net":[{"tradingsymbol":"KOTAKBANK"}]}}
                        """);
        var holdings =
                providerReturning(
                        """
                        {"status":"success","data":[{"tradingsymbol":"KOTAKBANK","quantity":0}]}
                        """);
        var orders =
                providerReturning(
                        """
{"status":"success","data":[{"order_id":null,"tradingsymbol":"KOTAKBANK","status":"OPEN"}]}
""");

        assertThrows(IllegalStateException.class, positions::positions);
        assertThrows(IllegalStateException.class, holdings::holdingSymbols);
        assertThrows(IllegalStateException.class, orders::orderBookSnapshot);
    }

    @SuppressWarnings("unchecked")
    private KiteOrderExecutionProvider providerReturning(String body) throws Exception {
        var client = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn(body);
        when(client.send(any(), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(response);

        var properties = new KiteConnectProperties();
        properties.setOrderRoutingEnabled(true);
        properties.setApiKey("test-key");
        var auth = mock(KiteAuthService.class);
        when(auth.currentAccessToken()).thenReturn("test-token");
        return new KiteOrderExecutionProvider(properties, auth, new ObjectMapper(), client);
    }

    @Test
    @SuppressWarnings("unchecked")
    void throttledReadPausesReadsWithoutPausingCancellation() throws Exception {
        var client = mock(HttpClient.class);
        HttpResponse<String> throttled = mock(HttpResponse.class);
        when(throttled.statusCode()).thenReturn(429);
        when(throttled.headers())
                .thenReturn(
                        HttpHeaders.of(
                                Map.of("Retry-After", List.of("30")), (name, value) -> true));
        HttpResponse<String> cancelled = mock(HttpResponse.class);
        when(cancelled.statusCode()).thenReturn(200);
        when(cancelled.body())
                .thenReturn("{\"status\":\"success\",\"data\":{\"order_id\":\"123\"}}");
        when(client.send(any(), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(throttled, cancelled);

        var properties = new KiteConnectProperties();
        properties.setOrderRoutingEnabled(true);
        properties.setApiKey("test-key");
        var auth = mock(KiteAuthService.class);
        when(auth.currentAccessToken()).thenReturn("test-token");
        var provider = new KiteOrderExecutionProvider(properties, auth, new ObjectMapper(), client);

        assertThrows(
                KiteOrderExecutionProvider.ReadRateLimitedException.class, provider::positions);
        assertThrows(
                KiteOrderExecutionProvider.ReadRateLimitedException.class,
                () -> provider.status("123"));
        assertEquals("123", provider.cancel("123").orderId());

        var requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client, times(2))
                .send(requests.capture(), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any());
        assertEquals(
                List.of("GET", "DELETE"),
                requests.getAllValues().stream().map(HttpRequest::method).toList());
    }
}
