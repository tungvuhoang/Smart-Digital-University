GRANT SELECT, INSERT, UPDATE ON TABLE enrollment_terms, seat_ledger, student_term_state,
    enrollment_pair_state, registrations, outbox_events TO enrollment_runtime;
GRANT SELECT, INSERT ON TABLE term_manifest_sections, catalog_projection, catalog_schedule_projection,
    inbox_events, audit_records, dead_messages, integrity_blocks TO enrollment_runtime;
GRANT UPDATE (status, resolved_at, resolved_by) ON TABLE dead_messages TO enrollment_runtime;
GRANT UPDATE (resolved_at) ON TABLE integrity_blocks TO enrollment_runtime;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE idempotency_requests TO enrollment_runtime;

ALTER TABLE idempotency_requests ENABLE ROW LEVEL SECURITY;
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_policies WHERE schemaname = 'public' AND tablename = 'idempotency_requests'
            AND policyname = 'enrollment_idempotency_delete_expired'
    ) THEN
        CREATE POLICY enrollment_idempotency_select ON idempotency_requests
            FOR SELECT TO enrollment_runtime USING (true);
        CREATE POLICY enrollment_idempotency_insert ON idempotency_requests
            FOR INSERT TO enrollment_runtime WITH CHECK (true);
        CREATE POLICY enrollment_idempotency_update ON idempotency_requests
            FOR UPDATE TO enrollment_runtime USING (true) WITH CHECK (true);
        CREATE POLICY enrollment_idempotency_delete_expired ON idempotency_requests
            FOR DELETE TO enrollment_runtime USING (expires_at <= clock_timestamp());
    END IF;
END $$;
