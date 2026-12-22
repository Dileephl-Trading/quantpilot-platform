package com.dileephl.marketscanner.service.push;

import com.dileephl.marketscanner.config.QuantPilotSecurityProperties;
import com.dileephl.marketscanner.config.WatchPushProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.Security;
import java.time.Duration;
import java.util.Base64;
import nl.martijndwars.webpush.AbstractPushService;
import nl.martijndwars.webpush.Encoding;
import nl.martijndwars.webpush.Notification;
import nl.martijndwars.webpush.Utils;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.jose4j.lang.JoseException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "scanner.watch-push.enabled", havingValue = "true")
public class WebPushTransport {
    private final PushRequestFactory push;
    private final String publicKey;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public WebPushTransport(WatchPushProperties properties, QuantPilotSecurityProperties security) {
        if (!security.enabled()) {
            throw new IllegalStateException("Mobile push requires QuantPilot authentication.");
        }
        Security.addProvider(new BouncyCastleProvider());
        try {
            URI subject = URI.create(properties.subject());
            if (!("mailto".equals(subject.getScheme()) || "https".equals(subject.getScheme()))
                    || !validPublicKey(properties.publicKey())
                    || !Utils.verifyKeyPair(Utils.loadPrivateKey(properties.privateKey()),
                            Utils.loadPublicKey(properties.publicKey()))) {
                throw new IllegalArgumentException();
            }
            push = new PushRequestFactory(properties.publicKey(), properties.privateKey(), properties.subject());
            publicKey = properties.publicKey();
        } catch (GeneralSecurityException | RuntimeException ex) {
            throw new IllegalStateException("Configure a valid VAPID key pair and contact for mobile push.");
        }
    }

    public String publicKey() {
        return publicKey;
    }

    public boolean validSubscription(String endpoint, String publicKey, String authSecret) {
        try {
            return WatchPushSubscriptions.supportedEndpoint(endpoint) && validPublicKey(publicKey)
                    && Base64.getUrlDecoder().decode(authSecret).length == 16;
        } catch (GeneralSecurityException | RuntimeException ex) {
            return false;
        }
    }

    int send(WatchPushSubscriptions.Subscription subscription, byte[] payload, int ttl)
            throws GeneralSecurityException, IOException, JoseException, InterruptedException {
        if (!WatchPushSubscriptions.supportedEndpoint(subscription.endpoint())) {
            return 400;
        }
        return http.send(prepare(subscription, payload, ttl), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    HttpRequest prepare(WatchPushSubscriptions.Subscription subscription, byte[] payload, int ttl)
            throws GeneralSecurityException, IOException, JoseException {
        var notification = new Notification(subscription.endpoint(), subscription.publicKey(),
                subscription.authSecret(), payload, ttl);
        return push.build(notification);
    }

    private static final class PushRequestFactory extends AbstractPushService<PushRequestFactory> {
        private PushRequestFactory(String publicKey, String privateKey, String subject)
                throws GeneralSecurityException {
            super(publicKey, privateKey, subject);
        }

        private HttpRequest build(Notification notification) throws GeneralSecurityException, IOException, JoseException {
            var post = prepareRequest(notification, Encoding.AES128GCM);
            var request = HttpRequest.newBuilder(URI.create(post.getUrl()))
                    .timeout(Duration.ofSeconds(5))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(post.getBody()));
            post.getHeaders().forEach(request::header);
            return request.build();
        }
    }

    private static boolean validPublicKey(String value) throws GeneralSecurityException {
        byte[] bytes = Base64.getUrlDecoder().decode(value);
        return bytes.length == 65 && bytes[0] == 4 && Utils.loadPublicKey(value) != null;
    }
}
