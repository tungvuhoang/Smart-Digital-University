GRANT SELECT, INSERT, UPDATE ON TABLE students TO student_runtime;
GRANT SELECT, INSERT ON TABLE student_status_history, audit_records TO student_runtime;
GRANT SELECT, INSERT, UPDATE ON TABLE outbox_events TO student_runtime;
