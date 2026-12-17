CREATE SCHEMA IF NOT EXISTS reporting;

CREATE TABLE reporting.daily_merchant_stats (
    id                     UUID        PRIMARY KEY,
    merchant_id            VARCHAR(64) NOT NULL,
    day                    DATE        NOT NULL,
    payments_count         BIGINT      NOT NULL DEFAULT 0,
    completed_amount_minor BIGINT      NOT NULL DEFAULT 0,
    refunded_amount_minor  BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT uq_daily_merchant_stats_merchant_day UNIQUE (merchant_id, day)
);
