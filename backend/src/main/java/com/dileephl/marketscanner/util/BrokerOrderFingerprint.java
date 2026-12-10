package com.dileephl.marketscanner.util;

import com.dileephl.marketscanner.dto.BrokerOrderRequest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class BrokerOrderFingerprint {

    private BrokerOrderFingerprint() {}

    public static String of(BrokerOrderRequest request) {
        String value =
                String.join(
                        "|",
                        String.valueOf(request.symbol()),
                        String.valueOf(request.side()),
                        String.valueOf(request.quantity()),
                        String.valueOf(request.orderType()),
                        String.valueOf(request.price()),
                        String.valueOf(request.triggerPrice()),
                        String.valueOf(request.product()),
                        String.valueOf(request.exchange()),
                        String.valueOf(request.validity()),
                        String.valueOf(request.stopPrice()));
        if (request.validityTtlMinutes() != null) value += "|" + request.validityTtlMinutes();
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte b : digest) result.append(String.format("%02x", b));
            return result.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }
}
