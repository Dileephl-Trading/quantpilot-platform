package com.dileephl.marketscanner.service.push;

import java.net.URI;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class WatchPushSubscriptions {
    private final JdbcTemplate jdbc;

    public WatchPushSubscriptions(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean active(String username, String endpoint) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM watch_push_subscription s JOIN app_user u ON u.id = s.user_id
                    WHERE s.endpoint = ? AND u.username = ? AND u.enabled
                )
                """, Boolean.class, endpoint, username));
    }

    public boolean register(String username, String endpoint, String publicKey, String authSecret) {
        return jdbc.update("""
                INSERT INTO watch_push_subscription (user_id, endpoint, public_key, auth_secret)
                SELECT id, ?, ?, ? FROM app_user WHERE username = ? AND enabled
                ON CONFLICT (endpoint) DO UPDATE SET
                    public_key = EXCLUDED.public_key, auth_secret = EXCLUDED.auth_secret
                WHERE watch_push_subscription.user_id = EXCLUDED.user_id
                """, endpoint, publicKey, authSecret, username) == 1;
    }

    public void unregister(String username, String endpoint) {
        jdbc.update("""
                DELETE FROM watch_push_subscription s USING app_user u
                WHERE s.user_id = u.id AND u.username = ? AND s.endpoint = ?
                """, username, endpoint);
    }

    List<Subscription> activeSubscriptions() {
        return jdbc.query("""
                SELECT s.id, s.endpoint, s.public_key, s.auth_secret, s.subscribed_at
                FROM watch_push_subscription s JOIN app_user u ON u.id = s.user_id
                WHERE u.enabled
                """, (row, index) -> new Subscription(row.getLong("id"), row.getString("endpoint"),
                row.getString("public_key"), row.getString("auth_secret"),
                row.getObject("subscribed_at", OffsetDateTime.class)));
    }

    void removeExpired(Subscription subscription) {
        jdbc.update("""
                DELETE FROM watch_push_subscription WHERE id = ? AND public_key = ? AND auth_secret = ?
                """, subscription.id(), subscription.publicKey(), subscription.authSecret());
    }

    static boolean supportedEndpoint(String value) {
        try {
            URI uri = URI.create(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || !value.equals(uri.toASCIIString()) || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)) {
                return false;
            }
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            return switch (host) {
                case "fcm.googleapis.com" -> uri.getRawPath().startsWith("/fcm/send/") || uri.getRawPath().startsWith("/wp/");
                case "updates.push.services.mozilla.com" -> uri.getRawPath().startsWith("/wpush/");
                default -> host.endsWith(".push.apple.com") && uri.getRawPath().length() > 1;
            };
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    record Subscription(long id, String endpoint, String publicKey, String authSecret,
            OffsetDateTime subscribedAt) {}
}
