-- Materialize Invoice heads already accepted by the Batch 1 Inbox.
INSERT INTO invoice_projection(invoice_id,student_id,term_id,status,amount_vnd,total_credits,
    due_at,paid_at,payment_id,aggregate_version,payload_hash,updated_at)
SELECT h.aggregate_id,(h.event_data->>'studentId')::uuid,(h.event_data->>'termId')::uuid,
    h.event_data->>'status',(h.event_data->>'amountVnd')::bigint,(h.event_data->>'totalCredits')::int,
    (h.event_data->>'dueAt')::timestamptz,(h.event_data->>'paidAt')::timestamptz,
    (h.event_data->>'paymentId')::uuid,h.aggregate_version,f.data_hash,
    coalesce(h.event_data->>'paidAt',h.event_data->>'issuedAt')::timestamptz
FROM event_projection_heads h JOIN inbox_fingerprints f
USING (consumer_name,aggregate_type,aggregate_id,aggregate_version)
WHERE h.consumer_name='sdu.analytics.events.v1' AND h.aggregate_type='Invoice';
