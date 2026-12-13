CREATE TABLE analytics_capture_authorization (
    authorization_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    mode text NOT NULL CHECK (mode IN ('FRESH_BOOTSTRAP', 'RESTORE_PENDING', 'RESTORED')),
    boundary timestamptz NOT NULL,
    actor text NOT NULL CHECK (length(actor) > 0),
    audit_reference text NOT NULL UNIQUE CHECK (length(audit_reference) > 0),
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (boundary <= recorded_at)
);

CREATE FUNCTION analytics_capture_allowed(closure_at timestamptz)
RETURNS boolean LANGUAGE sql STABLE AS $$
    SELECT coalesce((
        SELECT mode = 'FRESH_BOOTSTRAP' OR mode = 'RESTORED' AND closure_at > boundary
        FROM analytics_capture_authorization ORDER BY authorization_id DESC LIMIT 1
    ), false)
$$;

CREATE UNIQUE INDEX analytics_one_open_gap_per_reason
    ON analytics_recovery_gap(reason_code) WHERE repaired_by IS NULL;

GRANT SELECT ON analytics_capture_authorization TO analytics_runtime;
GRANT INSERT ON analytics_recovery_gap TO analytics_runtime;
GRANT USAGE ON SEQUENCE analytics_recovery_gap_gap_id_seq TO analytics_runtime;
GRANT INSERT, UPDATE ON analytics_operational_sample TO analytics_runtime;
