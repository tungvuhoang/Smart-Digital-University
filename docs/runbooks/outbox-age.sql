WITH backlog AS (
    SELECT count(*) AS unpublished_events,
           greatest(0, coalesce(extract(epoch FROM (clock_timestamp() - min(occurred_at))), 0))
               AS oldest_unpublished_seconds
    FROM outbox_events
    WHERE status <> 'PUBLISHED'
)
SELECT unpublished_events,
       oldest_unpublished_seconds,
       CASE WHEN oldest_unpublished_seconds > 60 THEN 'ALERT' ELSE 'OK' END AS alert_state
FROM backlog;
