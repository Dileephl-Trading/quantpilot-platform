package com.dileephl.marketscanner.controller;

import com.dileephl.marketscanner.service.push.WatchPushSubscriptions;
import com.dileephl.marketscanner.service.push.WebPushTransport;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/watch-push")
public class WatchPushController {
    // Cross-origin forms cannot set this header or use application/json.
    private static final String REQUESTED_WITH = "X-Requested-With=QuantPilot";

    private final Optional<WebPushTransport> transport;
    private final WatchPushSubscriptions subscriptions;

    public WatchPushController(Optional<WebPushTransport> transport, WatchPushSubscriptions subscriptions) {
        this.transport = transport;
        this.subscriptions = subscriptions;
    }

    @GetMapping
    public Configuration configuration() {
        return new Configuration(transport.isPresent(), transport.map(WebPushTransport::publicKey).orElse(null));
    }

    @PostMapping(path = "/status", headers = REQUESTED_WITH, consumes = MediaType.APPLICATION_JSON_VALUE)
    public Registration status(Principal user, @Valid @RequestBody Endpoint request) {
        return new Registration(transport.isPresent() && subscriptions.active(user.getName(), request.endpoint()));
    }

    @PostMapping(path = "/subscription", headers = REQUESTED_WITH, consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void subscribe(Principal user, @Valid @RequestBody Subscription request) {
        var sender = transport.orElseThrow(() -> new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE, "Mobile push is disabled."));
        if (!sender.validSubscription(request.endpoint(), request.keys().p256dh(), request.keys().auth())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This push subscription is unsupported.");
        }
        if (!subscriptions.register(user.getName(), request.endpoint(), request.keys().p256dh(), request.keys().auth())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This browser subscription is already registered.");
        }
    }

    @DeleteMapping(path = "/subscription", headers = REQUESTED_WITH, consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unsubscribe(Principal user, @Valid @RequestBody Endpoint request) {
        subscriptions.unregister(user.getName(), request.endpoint());
    }

    record Configuration(boolean enabled, String publicKey) {}
    record Registration(boolean active) {}
    record Endpoint(@NotBlank @Size(max = 2048) String endpoint) {}
    record Subscription(@NotBlank @Size(max = 2048) String endpoint, @Valid @NotNull Keys keys) {}
    record Keys(@NotBlank @Size(max = 128) String p256dh, @NotBlank @Size(max = 64) String auth) {}
}
