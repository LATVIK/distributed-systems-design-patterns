ALTER TABLE ledger_entries
    ADD COLUMN operation VARCHAR(16) NOT NULL DEFAULT 'CAPTURE';

CREATE UNIQUE INDEX ux_ledger_idem
    ON ledger_entries (payment_id, operation, account, direction);
