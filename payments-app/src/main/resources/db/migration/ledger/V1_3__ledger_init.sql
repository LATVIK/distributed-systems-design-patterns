CREATE SCHEMA IF NOT EXISTS ledger;

CREATE TABLE ledger.ledger_entries (
    id           UUID        PRIMARY KEY,
    payment_id   UUID        NOT NULL,
    merchant_id  VARCHAR(64) NOT NULL,
    account      VARCHAR(32) NOT NULL,
    direction    VARCHAR(16) NOT NULL,
    amount_minor BIGINT      NOT NULL,
    currency     VARCHAR(3)  NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_ledger_entries_payment_id
    ON ledger.ledger_entries (payment_id);

CREATE INDEX idx_ledger_entries_merchant_account_currency
    ON ledger.ledger_entries (merchant_id, account, currency);
