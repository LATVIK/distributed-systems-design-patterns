CREATE TABLE payments (
    id           UUID         PRIMARY KEY,
    merchant_id  VARCHAR(64)  NOT NULL,
    amount_minor BIGINT       NOT NULL,
    currency     VARCHAR(3)   NOT NULL,
    card_token   VARCHAR(128) NOT NULL,
    status       VARCHAR(32)  NOT NULL,
    provider_ref VARCHAR(128),
    created_at   TIMESTAMPTZ  NOT NULL,
    updated_at   TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_payments_card_token_created_at
    ON payments (card_token, created_at);

CREATE INDEX idx_payments_merchant_id
    ON payments (merchant_id);

CREATE TABLE fraud_decisions (
    id         UUID        PRIMARY KEY,
    payment_id UUID        NOT NULL REFERENCES payments (id),
    decision   VARCHAR(16) NOT NULL,
    reason     VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_fraud_decisions_payment_id
    ON fraud_decisions (payment_id);

CREATE TABLE ledger_entries (
    id           UUID        PRIMARY KEY,
    payment_id   UUID        NOT NULL REFERENCES payments (id),
    account      VARCHAR(32) NOT NULL,
    direction    VARCHAR(16) NOT NULL,
    amount_minor BIGINT      NOT NULL,
    currency     VARCHAR(3)  NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_ledger_entries_payment_id
    ON ledger_entries (payment_id);

CREATE TABLE notification_log (
    id         UUID        PRIMARY KEY,
    payment_id UUID        NOT NULL REFERENCES payments (id),
    type       VARCHAR(64) NOT NULL,
    payload    TEXT        NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_notification_log_payment_id
    ON notification_log (payment_id);

CREATE TABLE daily_merchant_stats (
    id                    UUID        PRIMARY KEY,
    merchant_id           VARCHAR(64) NOT NULL,
    day                   DATE        NOT NULL,
    payments_count        BIGINT      NOT NULL DEFAULT 0,
    completed_amount_minor BIGINT     NOT NULL DEFAULT 0,
    refunded_amount_minor BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT uq_daily_merchant_stats_merchant_day UNIQUE (merchant_id, day)
);
