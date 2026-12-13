CREATE TABLE analytics_baseline (
    baseline_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    cut_at timestamptz NOT NULL UNIQUE,
    inventory_digest char(64) NOT NULL CHECK (inventory_digest ~ '^[0-9a-f]{64}$'),
    actor text NOT NULL CHECK (length(actor) > 0),
    audit_reference text NOT NULL UNIQUE CHECK (length(audit_reference) > 0),
    topology jsonb NOT NULL CHECK (jsonb_typeof(topology) = 'object'),
    reconciliation jsonb NOT NULL CHECK (jsonb_typeof(reconciliation) = 'object'),
    certified_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (cut_at <= certified_at)
);

CREATE TABLE analytics_operational_sample (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    observed_at timestamptz NOT NULL,
    valid boolean NOT NULL,
    ready_depth bigint CHECK (ready_depth >= 0),
    unacked_depth bigint CHECK (unacked_depth >= 0),
    last_verified_empty_at timestamptz,
    CHECK (NOT valid OR (ready_depth IS NOT NULL AND unacked_depth IS NOT NULL)),
    CHECK (last_verified_empty_at <= observed_at)
);

CREATE TABLE analytics_recovery_gap (
    gap_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    reason_code text NOT NULL,
    detected_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    repaired_by bigint REFERENCES analytics_baseline (baseline_id)
);

GRANT SELECT ON analytics_baseline, analytics_operational_sample, analytics_recovery_gap TO analytics_runtime;
