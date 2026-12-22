package com.dileephl.marketscanner.service.push;

import com.dileephl.marketscanner.dto.WatchAlertView;
import com.dileephl.marketscanner.service.live.LiveMarketService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Comparator;
import org.jose4j.lang.JoseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "scanner.watch-push.enabled", havingValue = "true")
class WatchPushDelivery {
    private static final Logger log = LoggerFactory.getLogger(WatchPushDelivery.class);
    private static final int BATCH_SIZE = 20;

    private final JdbcTemplate jdbc;
    private final WatchPushSubscriptions subscriptions;
    private final WebPushTransport transport;
    private final LiveMarketService liveMarket;
    private final ObjectMapper json;

    WatchPushDelivery(JdbcTemplate jdbc, WatchPushSubscriptions subscriptions,
            WebPushTransport transport, LiveMarketService liveMarket, ObjectMapper json) {
        this.jdbc = jdbc;
        this.subscriptions = subscriptions;
        this.transport = transport;
        this.liveMarket = liveMarket;
        this.json = json;
    }

    @Scheduled(fixedDelay = 5000, scheduler = "watchPushScheduler")
    void sendRecentAlerts() throws InterruptedException, JsonProcessingException {
        var devices = subscriptions.activeSubscriptions();
        if (devices.isEmpty()) {
            return;
        }
        var alerts = liveMarket.recentWatchAlerts().stream()
                .sorted(Comparator.comparing((WatchAlertView alert) -> alert.strategy() == null)
                        .thenComparing(WatchAlertView::generatedAt, Comparator.reverseOrder()))
                .toList();
        int sent = 0;
        for (var alert : alerts) {
            OffsetDateTime expiresAt = alert.generatedAt().plusMinutes(2);
            var message = message(alert);
            byte[] payload = json.writeValueAsBytes(message);
            for (var device : devices) {
                int ttl = (int) Duration.between(OffsetDateTime.now(), expiresAt).toSeconds();
                if (ttl <= 0) {
                    break;
                }
                if (!alert.generatedAt().isBefore(device.subscribedAt()) && claim(device, message.tag(), expiresAt)) {
                    deliver(device, message.tag(), payload, ttl);
                    if (++sent == BATCH_SIZE) {
                        return;
                    }
                }
            }
        }
    }

    private boolean claim(WatchPushSubscriptions.Subscription device, String tag, OffsetDateTime expiresAt) {
        return jdbc.update("""
                INSERT INTO watch_push_delivery (subscription_id, event_tag, expires_at, next_attempt_at, attempts)
                SELECT s.id, ?, ?, clock_timestamp() + interval '20 seconds', 1
                FROM watch_push_subscription s JOIN app_user u ON u.id = s.user_id
                WHERE s.id = ? AND u.enabled
                ON CONFLICT (subscription_id, event_tag) DO UPDATE
                SET attempts = watch_push_delivery.attempts + 1,
                    next_attempt_at = EXCLUDED.next_attempt_at
                WHERE watch_push_delivery.attempts < 3
                  AND watch_push_delivery.next_attempt_at <= clock_timestamp()
                """, tag, expiresAt, device.id()) == 1;
    }

    private void deliver(WatchPushSubscriptions.Subscription device, String tag, byte[] payload, int ttl)
            throws InterruptedException {
        try {
            int status = transport.send(device, payload, ttl);
            if (status == 404 || status == 410) {
                subscriptions.removeExpired(device);
            } else if (status != 408 && status != 429 && status < 500) {
                finish(device, tag);
            }
            if (status < 200 || status >= 300) {
                log.debug("Watch push service returned HTTP {}", status);
            }
        } catch (IOException ex) {
            log.debug("Temporary watch push transport failure ({})", ex.getClass().getSimpleName());
        } catch (GeneralSecurityException | JoseException | RuntimeException ex) {
            log.warn("Watch push could not prepare a notification ({})", ex.getClass().getSimpleName());
            finish(device, tag);
        }
    }

    private void finish(WatchPushSubscriptions.Subscription device, String tag) {
        jdbc.update("""
                UPDATE watch_push_delivery SET next_attempt_at = NULL WHERE subscription_id = ? AND event_tag = ?
                """, device.id(), tag);
    }

    @Scheduled(fixedDelay = 3_600_000, scheduler = "watchPushScheduler")
    void pruneDeliveryHistory() {
        jdbc.update("DELETE FROM watch_push_delivery WHERE expires_at < now() - interval '1 hour'");
    }

    static Message message(WatchAlertView alert) {
        String strategy = alert.strategy();
        String tag = "quantpilot:" + alert.instrumentToken() + ":" + alert.candleStart().toInstant().toEpochMilli()
                + ":" + alert.type() + ":" + (strategy == null ? "scanner" : strategy);
        String title = alert.symbol() + " · " + alert.type().replace('_', ' ');
        String body;
        if (strategy == null) {
            body = "Scanner watch" + level("Signal price", alert.referencePrice())
                    + level("Invalidation", alert.invalidationReference());
        } else {
            String label = switch (strategy) {
                case "INTRADAY_PULLBACK" -> "Intraday trend pullback";
                case "SWING_PULLBACK" -> "Daily swing pullback";
                default -> strategy;
            };
            body = label + " (" + alert.timeframe() + ") · Entry " + inr(alert.entryLow())
                    + "–" + inr(alert.entryHigh()) + level("SL", alert.invalidationReference())
                    + level("Target", alert.targetPrice()) + " · Est. reward/risk "
                    + alert.rewardToRisk().stripTrailingZeros().toPlainString() + ":1";
        }
        return new Message(title, body, tag);
    }

    private static String level(String label, BigDecimal price) {
        return price == null ? "" : " · " + label + " " + inr(price);
    }

    private static String inr(BigDecimal price) {
        return "₹" + price.stripTrailingZeros().toPlainString();
    }

    record Message(String title, String body, String tag) {}
}
