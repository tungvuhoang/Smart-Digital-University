WITH pending AS (
    SELECT count(*) AS pending_count,
           greatest(0, coalesce(extract(epoch FROM (clock_timestamp() - min(pending_since))), 0))
               AS oldest_pending_seconds
    FROM draft_reconciliation_pending
), settings AS (
    SELECT coalesce(nullif(current_setting('sdu.billing_pending_age_seconds', true), ''), '60')::numeric
               AS threshold_seconds
)
SELECT pending_count, oldest_pending_seconds, threshold_seconds,
       CASE WHEN pending_count > 0 AND oldest_pending_seconds > threshold_seconds THEN 'ALERT' ELSE 'OK' END
           AS alert_state
FROM pending, settings;
