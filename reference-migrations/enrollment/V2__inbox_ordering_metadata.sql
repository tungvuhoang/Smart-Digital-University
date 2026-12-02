-- Retain V1 receipts. Require ordering metadata on every new inbox row.
ALTER TABLE inbox_events
    ADD COLUMN producer varchar(100),
    ADD COLUMN aggregate_type varchar(100),
    ADD COLUMN aggregate_id uuid,
    ADD COLUMN aggregate_version bigint,
    ADD COLUMN data_hash char(64),
    ADD CONSTRAINT ck_inbox_ordering_metadata CHECK (
        producer IS NOT NULL AND aggregate_type IS NOT NULL AND aggregate_id IS NOT NULL
        AND aggregate_version IS NOT NULL AND aggregate_version BETWEEN 1 AND 9007199254740991
        AND data_hash IS NOT NULL AND data_hash ~ '^[0-9a-f]{64}$'
    ) NOT VALID;

CREATE INDEX ix_inbox_aggregate_version ON inbox_events
    (consumer_name, producer, aggregate_type, aggregate_id, aggregate_version DESC);
