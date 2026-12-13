\set ON_ERROR_STOP on
BEGIN;

INSERT INTO analytics_capture_authorization(mode, boundary, actor, audit_reference)
VALUES ('RESTORE_PENDING', clock_timestamp(), :'actor', :'audit_reference');
TRUNCATE analytics_operational_sample;

-- A known mismatch remains open across subsequent recovery attempts.
INSERT INTO analytics_recovery_gap(reason_code)
VALUES ('RESTORE_UNVERIFIED') ON CONFLICT (reason_code) WHERE repaired_by IS NULL DO NOTHING;
COMMIT;
