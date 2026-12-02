package vn.sdu.enrollment.adapters.messaging;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

public final class OutboxStore {
    private final JdbcOperations jdbc;
    private final TransactionTemplate transaction;

    public OutboxStore(JdbcOperations jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public Batch claim() {
        return transaction.execute(status -> {
            int expired = jdbc.update("""
                    WITH expired AS (
                        SELECT event_id FROM outbox_events WHERE status='PUBLISHING'
                            AND lease_until <= clock_timestamp()
                        ORDER BY lease_until,event_id LIMIT 50 FOR UPDATE SKIP LOCKED
                    )
                    UPDATE outbox_events o SET status='PENDING', lease_until=NULL, claim_token=NULL,
                        next_attempt_at=clock_timestamp(), last_error_code='LEASE_EXPIRED'
                    FROM expired WHERE o.event_id=expired.event_id
                    """);
            var claims = jdbc.query("""
                    WITH due AS (
                        SELECT event_id FROM outbox_events WHERE status='PENDING'
                            AND next_attempt_at <= clock_timestamp()
                        ORDER BY next_attempt_at,event_id LIMIT 50 FOR UPDATE SKIP LOCKED
                    )
                    UPDATE outbox_events o SET status='PUBLISHING', claim_token=gen_random_uuid(),
                        lease_until=clock_timestamp()+interval '60 seconds', attempts=attempts+1
                    FROM due WHERE o.event_id=due.event_id
                    RETURNING o.event_id,o.correlation_id,o.event_type,o.routing_key,o.payload::text,
                        o.claim_token,o.attempts
                    """, (row, index) -> new Claim(row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                    row.getString(3), row.getString(4), row.getString(5), row.getObject(6, UUID.class), row.getLong(7)));
            return new Batch(expired, claims);
        });
    }

    public boolean complete(Claim claim, String failure) {
        if (failure == null) {
            return Boolean.TRUE.equals(transaction.execute(status -> jdbc.update("""
                    UPDATE outbox_events SET status='PUBLISHED', published_at=clock_timestamp(),
                        claim_token=NULL, lease_until=NULL, last_error_code=NULL
                    WHERE event_id=? AND status='PUBLISHING' AND claim_token=? AND lease_until>clock_timestamp()
                    """, claim.eventId(), claim.token()) == 1));
        }
        return Boolean.TRUE.equals(transaction.execute(status -> jdbc.update("""
                UPDATE outbox_events SET status='PENDING', claim_token=NULL, lease_until=NULL,
                    last_error_code=?, next_attempt_at=clock_timestamp()+make_interval(secs => ?)
                WHERE event_id=? AND status='PUBLISHING' AND claim_token=? AND lease_until>clock_timestamp()
                """, failure, backoff(claim.attempts()), claim.eventId(), claim.token()) == 1));
    }

    public Optional<Claim> archived(UUID eventId) {
        return jdbc.query("""
                SELECT event_id,correlation_id,event_type,routing_key,payload::text,attempts
                FROM outbox_events WHERE event_id=? AND status='PUBLISHED'
                """, (row, index) -> new Claim(row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                row.getString(3), row.getString(4), row.getString(5), UUID.randomUUID(), row.getLong(6)), eventId)
                .stream().findFirst();
    }

    private static double backoff(long attempts) {
        long seconds = 1L << (int) Math.min(attempts - 1, 6);
        double jitter = java.util.concurrent.ThreadLocalRandom.current().nextDouble(0.9, 1.1);
        return Math.clamp(seconds * jitter, 1, 60);
    }

    long pending() {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE status='PENDING'", Long.class);
    }

    double oldestUnpublishedSeconds() {
        return jdbc.queryForObject("""
                SELECT GREATEST(0,COALESCE(EXTRACT(EPOCH FROM (clock_timestamp()-min(occurred_at))),0))
                FROM outbox_events WHERE status<>'PUBLISHED'
                """, Double.class);
    }

    public record Claim(UUID eventId, UUID correlationId, String eventType, String routingKey, String payload,
                        UUID token, long attempts) {}

    public record Batch(int expired, List<Claim> claims) {}
}
