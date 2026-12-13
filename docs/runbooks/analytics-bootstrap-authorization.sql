\set ON_ERROR_STOP on
BEGIN;
LOCK TABLE analytics_capture_authorization, term_closures, term_cohorts IN SHARE ROW EXCLUSIVE MODE;
SELECT NOT EXISTS (SELECT FROM analytics_capture_authorization)
   AND NOT EXISTS (SELECT FROM term_closures)
   AND NOT EXISTS (SELECT FROM term_cohorts)
   AND NOT EXISTS (SELECT FROM inbox_events) AS empty_store \gset
\if :empty_store
    INSERT INTO analytics_capture_authorization(mode, boundary, actor, audit_reference)
    VALUES ('FRESH_BOOTSTRAP', clock_timestamp(), :'actor', :'audit_reference');
\else
    DO $$ BEGIN RAISE EXCEPTION 'Expected an empty store with verified first deployment evidence'; END $$;
\endif
COMMIT;
