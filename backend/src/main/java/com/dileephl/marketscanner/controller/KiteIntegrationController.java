package com.dileephl.marketscanner.controller;

import com.dileephl.marketscanner.config.KiteConnectProperties;
import com.dileephl.marketscanner.dto.KiteIntegrationStatus;
import com.dileephl.marketscanner.service.zerodha.KiteAuthService;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/integrations/zerodha")
public class KiteIntegrationController {

    private final KiteAuthService kiteAuthService;
    private final KiteConnectProperties properties;

    public KiteIntegrationController(
            KiteAuthService kiteAuthService, KiteConnectProperties properties) {
        this.kiteAuthService = kiteAuthService;
        this.properties = properties;
    }

    @GetMapping("/status")
    public ResponseEntity<KiteIntegrationStatus> status() {
        return ResponseEntity.ok(kiteAuthService.status());
    }

    @GetMapping("/login-url")
    public ResponseEntity<Map<String, String>> loginUrl() {
        return ResponseEntity.ok(Map.of("loginUrl", kiteAuthService.loginUrl()));
    }

    /** Exchanges the request token and redirects with connection status. */
    @GetMapping("/callback")
    public ResponseEntity<Void> callback(
            @RequestParam(name = "request_token", required = false) String requestToken,
            @RequestParam(name = "status", required = false) String status) {
        boolean success =
                "success".equalsIgnoreCase(status)
                        && requestToken != null
                        && !requestToken.isBlank();
        String result = "error";
        if (success) {
            try {
                kiteAuthService.completeLogin(requestToken);
                result = "connected";
            } catch (IllegalStateException ignored) {
                // Do not expose provider details or token material in the redirect URL.
            }
        }
        String redirect = spaRedirect(result);
        return ResponseEntity.status(303).header(HttpHeaders.LOCATION, redirect).build();
    }

    private String spaRedirect(String result) {
        URI callback = URI.create(properties.getRedirectUrl());
        String origin = callback.getScheme() + "://" + callback.getRawAuthority();
        return origin + "/#integration?kite=" + result;
    }
}
