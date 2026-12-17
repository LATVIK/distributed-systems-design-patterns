CREATE TABLE payments.payment_events (
    id             BIGSERIAL   PRIMARY KEY,
    event_id       UUID        NOT NULL UNIQUE,
    event_type     VARCHAR(64) NOT NULL,
    payment_id     UUID        NOT NULL,
    merchant_id    VARCHAR(64) NOT NULL,
    amount_minor   BIGINT      NOT NULL,
    currency       CHAR(3)     NOT NULL,
    occurred_at    TIMESTAMPTZ NOT NULL,
    schema_version INT         NOT NULL DEFAULT 1
);

CREATE INDEX idx_payment_events_occurred_at_id
    ON payments.payment_events (occurred_at, id);
