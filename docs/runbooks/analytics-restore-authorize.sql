\set ON_ERROR_STOP on
BEGIN;
LOCK TABLE analytics_capture_authorization IN SHARE ROW EXCLUSIVE MODE;
SELECT mode='RESTORE_PENDING'
    AND :'expected_cohort_sha256' ~ '^[0-9a-f]{64}$'
    AND :'expected_cohort_sha256'=:'actual_cohort_sha256'
    AND length(:'checkpoint_audit')>0 AS verified
FROM analytics_capture_authorization ORDER BY authorization_id DESC LIMIT 1 \gset
\if :verified
    INSERT INTO analytics_capture_authorization(mode, boundary, actor, audit_reference)
    VALUES ('RESTORED', clock_timestamp(), :'actor', :'checkpoint_audit');
\else
    DO $$ BEGIN RAISE EXCEPTION 'Original Analytics evidence has not been verified'; END $$;
\endif
COMMIT;
