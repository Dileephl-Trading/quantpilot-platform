package com.dileephl.marketscanner.integration.zerodha;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.model.CandleInterval;
import com.dileephl.marketscanner.service.zerodha.KiteAuthService;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

class KiteHistoricalRateLimitTest {

    @Test
    @SuppressWarnings("unchecked")
    void rateLimitResponseDefersOtherHistoricalRequests() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(429);
        when(response.headers())
                .thenReturn(
                        HttpHeaders.of(
                                Map.of("Retry-After", List.of("30")), (name, value) -> true));
        when(client.send(any(), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(response);
        KiteConnectProperties properties = new KiteConnectProperties();
        properties.setMarketDataEnabled(true);
        properties.setApiKey("test-key");
        properties.setApiSecret("test-secret");
        KiteAuthService auth = mock(KiteAuthService.class);
        when(auth.currentAccessToken()).thenReturn("test-token");
        when(auth.hasCurrentAccessToken()).thenReturn(true);
        KiteMarketDataProvider provider =
                new KiteMarketDataProvider(properties, auth, new ObjectMapper(), client);
        OffsetDateTime now = OffsetDateTime.now();

        assertThrows(
                IllegalStateException.class,
                () ->
                        provider.historicalCandles(
                                1, CandleInterval.FIVE_MINUTE, now.minusHours(1), now));
        assertThrows(
                IllegalStateException.class,
                () ->
                        provider.historicalCandles(
                                2, CandleInterval.FIVE_MINUTE, now.minusHours(1), now));

        verify(client).send(any(), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any());
    }
}
