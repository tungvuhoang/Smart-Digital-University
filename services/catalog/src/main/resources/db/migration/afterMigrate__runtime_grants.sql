GRANT SELECT, INSERT, UPDATE ON TABLE terms, courses, sections, preparation_jobs, outbox_events,
    dead_messages, idempotency_requests TO catalog_runtime;
GRANT SELECT, INSERT ON TABLE inbox_events, audit_records TO catalog_runtime;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE section_schedule_slots TO catalog_runtime;
GRANT DELETE ON TABLE idempotency_requests TO catalog_runtime;

ALTER TABLE idempotency_requests ENABLE ROW LEVEL SECURITY;
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'idempotency_requests'
            AND policyname = 'catalog_idempotency_delete_expired'
    ) THEN
        CREATE POLICY catalog_idempotency_select ON idempotency_requests
            FOR SELECT TO catalog_runtime USING (true);
        CREATE POLICY catalog_idempotency_insert ON idempotency_requests
            FOR INSERT TO catalog_runtime WITH CHECK (true);
        CREATE POLICY catalog_idempotency_update ON idempotency_requests
            FOR UPDATE TO catalog_runtime USING (true) WITH CHECK (true);
        CREATE POLICY catalog_idempotency_delete_expired ON idempotency_requests
            FOR DELETE TO catalog_runtime USING (expires_at <= clock_timestamp());
    END IF;
END $$;
