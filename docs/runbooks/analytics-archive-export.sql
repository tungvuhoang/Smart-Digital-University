\set ON_ERROR_STOP on
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;

-- Run independently on each producer's own database with its authorized operator.
-- Keep mutation traffic paused, drain pending publications, then pause publishers.
SELECT set_config('sdu.analytics_boundary', :'boundary', true) AS recovery_boundary \gset
DO $$
BEGIN
    IF current_setting('sdu.analytics_boundary')::timestamptz > clock_timestamp() THEN
        RAISE EXCEPTION 'Recovery boundary is in the future';
    END IF;
    IF EXISTS (
        SELECT FROM outbox_events
        WHERE created_at <= current_setting('sdu.analytics_boundary')::timestamptz
          AND status <> 'PUBLISHED' AND routing_key IN (
            'university.student.status-changed.v1',
            'university.catalog.section-published.v1',
            'university.enrollment.term-opened.v1',
            'university.enrollment.term-closed.v1',
            'university.enrollment.created.v1',
            'university.enrollment.cancelled.v1',
            'university.billing.invoice-issued.v1',
            'university.billing.payment-recorded.v1',
            'university.integration.status-changed.v1'
        )
    ) THEN
        RAISE EXCEPTION 'Pending publications precede the recovery boundary';
    END IF;
END
$$;

SELECT jsonb_build_object('eventId', event_id, 'route', routing_key, 'hash', payload_hash, 'body', payload)
    FROM outbox_events
    WHERE status = 'PUBLISHED'
      AND created_at <= current_setting('sdu.analytics_boundary')::timestamptz
      AND routing_key IN (
        'university.student.status-changed.v1',
        'university.catalog.section-published.v1',
        'university.enrollment.term-opened.v1',
        'university.enrollment.term-closed.v1',
        'university.enrollment.created.v1',
        'university.enrollment.cancelled.v1',
        'university.billing.invoice-issued.v1',
        'university.billing.payment-recorded.v1',
        'university.integration.status-changed.v1'
      )
    ORDER BY event_id;
COMMIT;
