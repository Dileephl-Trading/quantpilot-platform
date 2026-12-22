package com.dileephl.marketscanner.service.push;

import static org.assertj.core.api.Assertions.assertThat;

import com.dileephl.marketscanner.config.QuantPilotSecurityProperties;
import com.dileephl.marketscanner.config.WatchPushProperties;
import com.dileephl.marketscanner.dto.WatchAlertView;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Security;
import java.security.spec.ECGenParameterSpec;
import java.time.OffsetDateTime;
import java.util.Base64;
import nl.martijndwars.webpush.Utils;
import org.bouncycastle.jce.interfaces.ECPrivateKey;
import org.bouncycastle.jce.interfaces.ECPublicKey;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.Test;

class WatchPushTest {
    @Test
    void allowsOnlySupportedBrowserPushEndpoints() {
        assertThat(WatchPushSubscriptions.supportedEndpoint("https://fcm.googleapis.com/fcm/send/device")).isTrue();
        assertThat(WatchPushSubscriptions.supportedEndpoint("https://updates.push.services.mozilla.com/wpush/v2/device")).isTrue();
        assertThat(WatchPushSubscriptions.supportedEndpoint("https://web.push.apple.com/device")).isTrue();
        assertThat(WatchPushSubscriptions.supportedEndpoint("http://fcm.googleapis.com/fcm/send/device")).isFalse();
        assertThat(WatchPushSubscriptions.supportedEndpoint("https://fcm.googleapis.com:444/fcm/send/device")).isFalse();
        assertThat(WatchPushSubscriptions.supportedEndpoint("https://user@fcm.googleapis.com/fcm/send/device")).isFalse();
        assertThat(WatchPushSubscriptions.supportedEndpoint("https://fcm.googleapis.com.evil.example/fcm/send/device")).isFalse();
        assertThat(WatchPushSubscriptions.supportedEndpoint("https://fcm.googleapis.com/v1/other-api")).isFalse();
    }

    @Test
    void preparesAnAuthenticatedEncryptedPushWithTheRequestedLifetime() throws Exception {
        Security.addProvider(new BouncyCastleProvider());
        var generator = KeyPairGenerator.getInstance("EC", "BC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair vapid = generator.generateKeyPair();
        var transport = new WebPushTransport(
                new WatchPushProperties(true, "mailto:ops@example.com", publicKey(vapid),
                        encode(Utils.encode((ECPrivateKey) vapid.getPrivate()))),
                new QuantPilotSecurityProperties(true, null, 120));

        String endpoint = "https://fcm.googleapis.com/fcm/send/test-device";
        String userPublicKey = publicKey(generator.generateKeyPair());
        String userAuth = encode(new byte[16]);
        assertThat(transport.validSubscription(endpoint, userPublicKey, userAuth)).isTrue();
        assertThat(transport.validSubscription(endpoint, userPublicKey, "AA")).isFalse();

        byte[] body = "test watch alert".getBytes(StandardCharsets.UTF_8);
        var request = transport.prepare(new WatchPushSubscriptions.Subscription(
                1, endpoint, userPublicKey, userAuth, OffsetDateTime.now()), body, 25);
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.uri().getHost()).isEqualTo("fcm.googleapis.com");
        assertThat(request.headers().firstValue("TTL")).contains("25");
        assertThat(request.headers().firstValue("Content-Encoding")).contains("aes128gcm");
        assertThat(request.headers().firstValue("Authorization").orElseThrow()).startsWith("vapid t=");
        assertThat(request.bodyPublisher().orElseThrow().contentLength()).isGreaterThan(body.length);
    }

    @Test
    void includesExecutionLevelsOnlyForQualifiedSetups() {
        var candle = OffsetDateTime.parse("2026-12-22T10:20:00+05:30");
        var raw = new WatchAlertView(14, "SBIN", "WATCH_SHORT", candle, candle.plusMinutes(5),
                new BigDecimal("704"), new BigDecimal("710"), null, null, null, null, null, null);
        var qualified = new WatchAlertView(14, "SBIN", "WATCH_SHORT", candle, candle.plusMinutes(5),
                new BigDecimal("704"), new BigDecimal("710"), "INTRADAY_PULLBACK", "5m",
                new BigDecimal("703.50"), new BigDecimal("704"), new BigDecimal("690"), new BigDecimal("2.00"));

        var scannerMessage = WatchPushDelivery.message(raw);
        assertThat(scannerMessage.title()).isEqualTo("SBIN · WATCH SHORT");
        assertThat(scannerMessage.body()).contains("Signal price ₹704", "Invalidation ₹710");

        var qualifiedMessage = WatchPushDelivery.message(qualified);
        assertThat(qualifiedMessage.tag()).isNotEqualTo(scannerMessage.tag());
        assertThat(qualifiedMessage.body()).contains("Intraday trend pullback (5m)", "Entry ₹703.5–₹704",
                "SL ₹710", "Target ₹690", "reward/risk 2:1");
    }

    private static String publicKey(KeyPair pair) {
        return encode(Utils.encode((ECPublicKey) pair.getPublic()));
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
