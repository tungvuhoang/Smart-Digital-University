-- Materialize the last accepted status per Integration target and evaluate it once on upgrade.
WITH accepted AS (
    SELECT aggregate_id,event_data AS data
    FROM event_projection_heads
    WHERE consumer_name='sdu.analytics.events.v1' AND aggregate_type='IntegrationTargetState'
), applied AS (
    INSERT INTO integration_projection(aggregate_id,target,resource_key,desired_version,status_version,
        sync_status,student_id,term_id,last_error_code,task_id,source_aggregate_id,updated_at)
    SELECT aggregate_id,data->>'target',data->>'resourceKey',(data->>'desiredVersion')::bigint,
        (data->>'statusVersion')::bigint,data->>'syncStatus',(data->>'studentId')::uuid,(data->>'termId')::uuid,
        data->>'lastErrorCode',(data->>'taskId')::uuid,(data->>'sourceAggregateId')::uuid,(data->>'updatedAt')::timestamptz
    FROM accepted RETURNING *
)
INSERT INTO alerts(alert_id,rule_code,rule_version,resource_key,student_id,term_id,severity,status,
    evidence,detected_at,updated_at)
SELECT gen_random_uuid(),r.rule_code,r.rule_version,p.target||':'||p.resource_key,p.student_id,p.term_id,
    CASE WHEN p.target='ACCOUNTING' AND p.last_error_code IN
        ('ACCOUNTING_IDENTITY_CONFLICT','ACCOUNTING_ACCEPTANCE_CONFLICT','IDEMPOTENCY_CONFLICT','INVOICE_ALREADY_POSTED')
    THEN 'CRITICAL' ELSE 'WARNING' END,'OPEN',a.data - ARRAY['studentId','termId'],
    statement_timestamp(),statement_timestamp()
FROM applied p JOIN accepted a USING(aggregate_id)
JOIN alert_rules r ON r.rule_code='INTEGRATION_FAILURE' AND r.enabled AND r.rule_version=1
WHERE p.sync_status IN ('FAILED','FAILED_NONRETRYABLE');
