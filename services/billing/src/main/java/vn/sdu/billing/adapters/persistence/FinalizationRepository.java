package vn.sdu.billing.adapters.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.sdu.billing.domain.EnrollmentLifecycle;

public final class FinalizationRepository {
    private final JdbcTemplate jdbc;

    public FinalizationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Run find(UUID term) {
        return jdbc.query("""
                SELECT run_id,term_id,closure_id,status,expected_registration_count,expected_snapshot_hash,
                       loaded_registration_count,issued_invoice_count,void_invoice_count,last_error_code,completed_at
                FROM billing_finalization_runs WHERE term_id=?
                """, (row, index) -> map(row), term).stream().findFirst().orElse(null);
    }

    public boolean insert(UUID id, EnrollmentLifecycle closed, String subject) {
        return jdbc.update("""
                INSERT INTO billing_finalization_runs(run_id,term_id,closure_id,status,expected_registration_count,
                    expected_snapshot_hash,requested_by) VALUES (?,?,?,'PENDING',?,?,?)
                ON CONFLICT (closure_id) DO NOTHING
                """, id, closed.termId(), closed.closureId(), Math.toIntExact(closed.count()),
                closed.snapshotHash(), subject) == 1;
    }

    public void pending(UUID term) {
        jdbc.update("UPDATE billing_term_state SET finalization_status='PENDING' WHERE term_id=?", term);
    }

    public UUID nextTerm() {
        return jdbc.queryForList("""
                SELECT r.term_id FROM billing_finalization_runs r JOIN billing_term_state t ON t.term_id=r.term_id
                WHERE t.snapshot_status<>'VERIFIED' AND (
                    r.status='PENDING'
                    OR (r.status='LOADING_SNAPSHOT' AND (r.lease_until IS NULL OR r.lease_until<=clock_timestamp()))
                    OR (r.status='FAILED_RETRYABLE' AND r.updated_at<=clock_timestamp()-interval '2 seconds')
                )
                ORDER BY r.updated_at,r.run_id LIMIT 1
                """, UUID.class).stream().findFirst().orElse(null);
    }

    public Claim claim(UUID term, UUID token) {
        jdbc.update("""
                UPDATE billing_finalization_runs SET status='PENDING',updated_at=clock_timestamp()
                WHERE term_id=? AND status='FAILED_RETRYABLE'
                    AND updated_at<=clock_timestamp()-interval '2 seconds'
                """, term);
        return jdbc.query("""
                UPDATE billing_finalization_runs
                SET status='LOADING_SNAPSHOT',claim_token=?,lease_until=clock_timestamp()+interval '10 seconds',
                    updated_at=clock_timestamp()
                WHERE term_id=? AND (status='PENDING' OR
                    (status='LOADING_SNAPSHOT' AND (lease_until IS NULL OR lease_until<=clock_timestamp())))
                RETURNING run_id,term_id,closure_id,expected_registration_count,expected_snapshot_hash,
                          loaded_registration_count,snapshot_cursor,claim_token
                """, (row, index) -> new Claim(row.getObject("run_id", UUID.class), row.getObject("term_id", UUID.class),
                row.getObject("closure_id", UUID.class), row.getInt("expected_registration_count"),
                row.getString("expected_snapshot_hash"), row.getInt("loaded_registration_count"),
                row.getString("snapshot_cursor"), row.getObject("claim_token", UUID.class)), token, term)
                .stream().findFirst().orElse(null);
    }

    public boolean locksCurrentClaim(Claim claim) {
        return !jdbc.queryForList("""
                SELECT run_id FROM billing_finalization_runs
                WHERE run_id=? AND status='LOADING_SNAPSHOT' AND claim_token=?
                    AND snapshot_cursor IS NOT DISTINCT FROM ? AND loaded_registration_count=?
                    AND lease_until>clock_timestamp()
                FOR UPDATE
                """, UUID.class, claim.runId(), claim.token(), claim.cursor(), claim.loaded()).isEmpty();
    }

    public void checkpoint(Claim claim, int count, String cursor) {
        completePage(claim, count, cursor, "LOADING_SNAPSHOT");
    }

    public void freeze(Claim claim, int count) {
        // The loader holds the term lock and its current claim. Inbox writes for the term wait here.
        jdbc.update("""
                INSERT INTO finalization_students(run_id,student_id,status)
                SELECT ?,students.student_id,'PENDING'
                FROM (
                    SELECT student_id FROM final_registration_snapshot WHERE closure_id=?
                    UNION
                    SELECT student_id FROM invoices WHERE term_id=? AND status='DRAFT'
                ) students
                ON CONFLICT (run_id,student_id) DO NOTHING
                """, claim.runId(), claim.closureId(), claim.termId());
        jdbc.update("""
                WITH superseded AS (
                   DELETE FROM draft_reconciliation_pending WHERE term_id=?
                   RETURNING student_id,term_id,pending_since
                )
                INSERT INTO audit_records(audit_id,actor_issuer,actor_subject,action,resource_id,correlation_id,
                    outcome,reason,metadata)
                SELECT gen_random_uuid(),'urn:sdu:billing','snapshot-loader','DRAFT_RECONCILIATION_SUPERSEDED',
                    ?,?,'SUCCESS','VERIFIED_SNAPSHOT',
                    jsonb_build_object('studentId',student_id,'termId',term_id,'pendingSince',pending_since,'closureId',?::uuid)
                FROM superseded
                """, claim.termId(), claim.runId(), claim.token(), claim.closureId());
        completePage(claim, count, null, "SNAPSHOT_VERIFIED");
        setTermProgress(claim.termId(), "SNAPSHOT_VERIFIED", "VERIFIED");
        jdbc.update("""
                INSERT INTO audit_records(audit_id,actor_issuer,actor_subject,action,resource_id,correlation_id,
                    outcome,metadata)
                VALUES (?,'urn:sdu:billing','snapshot-loader','FINALIZATION_SNAPSHOT_VERIFIED',?,?,'SUCCESS',
                    jsonb_build_object('termId',?::uuid,'closureId',?::uuid,'registrationCount',?::integer,
                        'snapshotHash',?::text))
                """, UUID.randomUUID(), claim.runId(), claim.token(), claim.termId(), claim.closureId(), count,
                claim.expectedHash());
    }

    private void completePage(Claim claim, int count, String cursor, String status) {
        jdbc.update("""
                UPDATE billing_finalization_runs SET status=?,loaded_registration_count=?,snapshot_cursor=?,
                    claim_token=NULL,lease_until=NULL,last_error_code=NULL,updated_at=clock_timestamp()
                WHERE run_id=?
                """, status, count, cursor, claim.runId());
    }

    public void loading(UUID term) {
        setTermProgress(term, "LOADING_SNAPSHOT", "LOADING");
    }

    public void failed(Claim claim, String code, boolean retryable) {
        String status = retryable ? "FAILED_RETRYABLE" : "FAILED_NONRETRYABLE";
        jdbc.update("""
                UPDATE billing_finalization_runs
                SET status=?,claim_token=NULL,lease_until=NULL,last_error_code=?,updated_at=clock_timestamp()
                WHERE run_id=?
                """, status, code, claim.runId());
        setTermProgress(claim.termId(), status, "LOADING");
    }

    private void setTermProgress(UUID term, String status, String snapshotStatus) {
        jdbc.update("""
                UPDATE billing_term_state SET finalization_status=?,snapshot_status=? WHERE term_id=?
                """, status, snapshotStatus, term);
    }

    private static Run map(ResultSet row) throws SQLException {
        var completed = row.getObject("completed_at", OffsetDateTime.class);
        return new Run(row.getObject("run_id", UUID.class), row.getObject("term_id", UUID.class),
                row.getObject("closure_id", UUID.class), row.getString("status"),
                row.getInt("expected_registration_count"), row.getString("expected_snapshot_hash"),
                row.getInt("loaded_registration_count"), row.getInt("issued_invoice_count"),
                row.getInt("void_invoice_count"), row.getString("last_error_code"),
                completed == null ? null : completed.toInstant());
    }

    public record Run(UUID runId, UUID termId, UUID closureId, String status, int expectedRegistrationCount,
                      String expectedSnapshotHash, int loadedRegistrationCount, int issuedInvoiceCount,
                      int voidInvoiceCount, String lastErrorCode, Instant completedAt) {}

    public record Claim(UUID runId, UUID termId, UUID closureId, int expectedCount, String expectedHash,
                        int loaded, String cursor, UUID token) {}
}
