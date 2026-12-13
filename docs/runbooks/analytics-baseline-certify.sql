\set ON_ERROR_STOP on
BEGIN ISOLATION LEVEL REPEATABLE READ;
LOCK TABLE analytics_baseline, analytics_recovery_gap, analytics_capture_authorization,
    analytics_operational_sample IN SHARE ROW EXCLUSIVE MODE;

CREATE TEMP TABLE verified_archive (
    producer text NOT NULL CHECK (producer IN ('student','catalog','enrollment','billing','integration')),
    event_id uuid PRIMARY KEY,
    event_type text NOT NULL,
    envelope_hash char(64) NOT NULL CHECK (envelope_hash ~ '^[a-f0-9]{64}$'),
    aggregate_type text NOT NULL,
    aggregate_id uuid NOT NULL,
    aggregate_version bigint NOT NULL CHECK (aggregate_version > 0),
    data_hash char(64) NOT NULL CHECK (data_hash ~ '^[a-f0-9]{64}$'),
    data_base64 text NOT NULL
) ON COMMIT DROP;
\copy verified_archive FROM 'student.verified.csv' CSV
\copy verified_archive FROM 'catalog.verified.csv' CSV
\copy verified_archive FROM 'enrollment.verified.csv' CSV
\copy verified_archive FROM 'billing.verified.csv' CSV
\copy verified_archive FROM 'integration.verified.csv' CSV

CREATE TEMP TABLE expected_heads ON COMMIT DROP AS
SELECT DISTINCT ON (aggregate_type, aggregate_id)
    aggregate_type, aggregate_id, aggregate_version, data_hash,
    convert_from(decode(data_base64,'base64'),'UTF8')::jsonb AS event_data
FROM verified_archive
ORDER BY aggregate_type, aggregate_id, aggregate_version DESC;

SELECT NOT EXISTS (
    SELECT FROM verified_archive a
    LEFT JOIN inbox_events r ON r.consumer_name='sdu.analytics.events.v1' AND r.event_id=a.event_id
    LEFT JOIN inbox_fingerprints f ON f.consumer_name=r.consumer_name AND f.aggregate_type=a.aggregate_type
        AND f.aggregate_id=a.aggregate_id AND f.aggregate_version=a.aggregate_version
    WHERE r.event_id IS NULL OR r.event_type<>a.event_type
       OR r.payload_hash IS DISTINCT FROM a.envelope_hash OR f.data_hash IS DISTINCT FROM a.data_hash
) AND NOT EXISTS (
    SELECT FROM inbox_events r WHERE r.consumer_name='sdu.analytics.events.v1'
    AND NOT EXISTS (SELECT FROM verified_archive a WHERE a.event_id=r.event_id)
) AND NOT EXISTS (
    SELECT FROM expected_heads a
    FULL JOIN (
        SELECT h.aggregate_type,h.aggregate_id,h.aggregate_version,f.data_hash,h.event_data
        FROM event_projection_heads h JOIN inbox_fingerprints f
            USING (consumer_name, aggregate_type, aggregate_id, aggregate_version)
        WHERE h.consumer_name='sdu.analytics.events.v1'
    ) h USING (aggregate_type, aggregate_id)
    WHERE a.aggregate_version IS DISTINCT FROM h.aggregate_version OR a.data_hash IS DISTINCT FROM h.data_hash
       OR a.event_data IS DISTINCT FROM h.event_data
) AND EXISTS (
    SELECT FROM analytics_operational_sample s
    WHERE s.valid AND s.observed_at BETWEEN clock_timestamp()-interval '60 seconds' AND clock_timestamp()
      AND s.observed_at >= :'boundary'::timestamptz
      AND s.ready_depth=0 AND s.unacked_depth=0
      AND NOT EXISTS (
          SELECT FROM analytics_recovery_gap g WHERE g.repaired_by IS NULL AND g.detected_at > s.observed_at
      )
) AND (SELECT mode FROM analytics_capture_authorization ORDER BY authorization_id DESC LIMIT 1)
    IN ('FRESH_BOOTSTRAP', 'RESTORED') AS reconciled \gset
\if :reconciled
    INSERT INTO analytics_baseline(cut_at, inventory_digest, actor, audit_reference, topology, reconciliation)
    SELECT :'boundary'::timestamptz,
        encode(sha256(convert_to(coalesce(string_agg(to_jsonb(a)::text, E'\n' ORDER BY event_id), ''), 'UTF8')), 'hex'),
        :'actor', :'audit_reference',
        jsonb_build_object('requiredBindings', 9, 'observedAt', (SELECT observed_at FROM analytics_operational_sample)),
        jsonb_build_object('receiptCount', count(*), 'authorityAudit', :'authority_audit',
            'archiveAudit', :'archive_audit', 'replayAudit', :'replay_audit')
    FROM verified_archive a
    HAVING length(:'authority_audit')>0 AND length(:'archive_audit')>0 AND length(:'replay_audit')>0
    RETURNING baseline_id \gset
    UPDATE analytics_recovery_gap SET repaired_by = :baseline_id WHERE repaired_by IS NULL;
\else
    DO $$ BEGIN RAISE EXCEPTION 'Recovery coverage, receipt/fingerprint reconciliation or sample incomplete'; END $$;
\endif
COMMIT;
