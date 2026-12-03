package vn.sdu.enrollment.adapters.persistence;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Repository;

@Repository
public class TermOpenRepository {
    private final JdbcOperations jdbc;

    public TermOpenRepository(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    public void boundWaits() {
        jdbc.execute("SET LOCAL lock_timeout = '1s'");
        jdbc.execute("SET LOCAL statement_timeout = '3s'");
    }

    public Optional<Term> lock(UUID id) {
        return jdbc.query("""
                SELECT lifecycle_status,lifecycle_version,registration_open_at,registration_close_at,payment_due_at,
                    fee_policy_id,unit_price_vnd,ready_at
                FROM enrollment_terms WHERE term_id=? FOR UPDATE
                """, (row, index) -> new Term(id, row.getString(1), row.getLong(2), row.getObject(3, OffsetDateTime.class),
                row.getObject(4, OffsetDateTime.class), row.getObject(5, OffsetDateTime.class), row.getObject(6, UUID.class),
                row.getLong(7), row.getObject(8, OffsetDateTime.class)), id).stream().findFirst();
    }

    public Preconditions preconditions(UUID id) {
        return jdbc.queryForObject("""
                SELECT (%s), (%s) FROM enrollment_terms t WHERE t.term_id=?
                """.formatted(ReadinessConditions.BLOCKED, ReadinessConditions.COMPLETE),
                (row, index) -> new Preconditions(row.getBoolean(1), row.getBoolean(2)), id);
    }

    public OffsetDateTime clock() {
        return jdbc.queryForObject("SELECT clock_timestamp()", (row, index) -> row.getObject(1, OffsetDateTime.class));
    }

    public void open(UUID termId, long version, OffsetDateTime openedAt) {
        int updated = jdbc.update("""
                UPDATE enrollment_terms SET lifecycle_status='OPEN',lifecycle_version=?,opened_at=?,updated_at=?
                WHERE term_id=? AND lifecycle_status='READY'
                """, version, openedAt, openedAt, termId);
        if (updated != 1) throw new IllegalStateException("Locked enrollment term could not be opened");
    }

    public void audit(UUID term, String issuer, String subject, UUID correlation, String outcome, String reason) {
        jdbc.update("""
                INSERT INTO audit_records (audit_id,actor_issuer,actor_subject,action,resource_id,correlation_id,outcome,reason)
                VALUES (?,?,?,'TERM_OPEN',?,?,?,?)
                """, UUID.randomUUID(), issuer, subject, term, correlation, outcome, reason);
    }

    public record Term(UUID id, String status, long version, OffsetDateTime openAt, OffsetDateTime closeAt,
                       OffsetDateTime dueAt, UUID feePolicyId, long unitPrice, OffsetDateTime readyAt) {}

    public record Preconditions(boolean blocked, boolean complete) {}
}
