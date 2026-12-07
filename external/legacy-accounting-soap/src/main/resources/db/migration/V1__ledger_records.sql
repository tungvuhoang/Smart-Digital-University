CREATE TABLE ledger_records (
    payment_id UUID PRIMARY KEY,
    invoice_id UUID NOT NULL UNIQUE,
    amount_vnd BIGINT NOT NULL CHECK (amount_vnd > 0),
    paid_at TIMESTAMPTZ NOT NULL,
    request_hash CHAR(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    accepted_reference VARCHAR(100) NOT NULL UNIQUE CHECK (length(accepted_reference) > 0),
    accepted_at TIMESTAMPTZ NOT NULL
);

GRANT SELECT, INSERT ON ledger_records TO legacy_accounting_runtime;
