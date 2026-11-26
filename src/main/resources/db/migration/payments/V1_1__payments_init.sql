CREATE SCHEMA IF NOT EXISTS payments;

CREATE TABLE payments.payments (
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
    ON payments.payments (card_token, created_at);

CREATE INDEX idx_payments_merchant_id
    ON payments.payments (merchant_id);
