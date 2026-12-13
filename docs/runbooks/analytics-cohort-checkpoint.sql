\set ON_ERROR_STOP on
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL TIME ZONE 'UTC';
COPY (
    SELECT term.term_id, term.closure_id, cohort.cohort_id, cohort.cohort_as_of,
        cohort.expected_count, cohort.cohort_hash, cohort.status,
        members.member_count, members.member_digest, alerts.alert_digest,
        closure.expected_registration_count, closure.expected_snapshot_hash, term.snapshot_status,
        snapshot.registration_count, snapshot.registration_digest
    FROM term_cohorts cohort
    JOIN term_closures closure USING (term_id)
    JOIN term_projection term USING (term_id, closure_id)
    CROSS JOIN LATERAL (
        SELECT count(*) AS member_count,
            encode(sha256(convert_to(coalesce(string_agg(student_id::text, ',' ORDER BY student_id), ''), 'UTF8')),
                'hex') AS member_digest
        FROM term_cohort_students WHERE cohort_id=cohort.cohort_id
    ) members
    CROSS JOIN LATERAL (
        SELECT encode(sha256(convert_to(coalesce(jsonb_agg(to_jsonb(a) ORDER BY a.alert_id)::text, '[]'), 'UTF8')),
            'hex') AS alert_digest
        FROM alerts a WHERE a.term_id=cohort.term_id AND a.rule_code='LOW_CREDITS'
    ) alerts
    CROSS JOIN LATERAL (
        SELECT count(*) AS registration_count,
            encode(sha256(convert_to(coalesce(jsonb_agg(to_jsonb(r) ORDER BY r.registration_id)::text, '[]'),
                'UTF8')), 'hex') AS registration_digest
        FROM final_term_registrations r WHERE r.closure_id=term.closure_id
    ) snapshot
    ORDER BY term.term_id
) TO STDOUT WITH (FORMAT csv, HEADER);
COMMIT;
