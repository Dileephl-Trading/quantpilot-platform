CREATE TABLE watch_push_subscription (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    endpoint VARCHAR(2048) NOT NULL UNIQUE,
    public_key VARCHAR(128) NOT NULL,
    auth_secret VARCHAR(64) NOT NULL,
    subscribed_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE watch_push_delivery (
    subscription_id BIGINT NOT NULL REFERENCES watch_push_subscription(id) ON DELETE CASCADE,
    event_tag TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    next_attempt_at TIMESTAMPTZ,
    attempts SMALLINT NOT NULL,
    PRIMARY KEY (subscription_id, event_tag)
);

CREATE INDEX watch_push_delivery_expiry_idx ON watch_push_delivery (expires_at);
