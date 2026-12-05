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

    public UUID nextIssuanceTerm() {
        return jdbc.queryForList("""
                SELECT r.term_id FROM billing_finalization_runs r JOIN billing_term_state t ON t.term_id=r.term_id
                WHERE t.snapshot_status='VERIFIED' AND (
                    r.status IN ('PENDING','SNAPSHOT_VERIFIED')
                    OR (r.status='PROCESSING' AND (r.lease_until IS NULL OR r.lease_until<=clock_timestamp()))
                    OR (r.status='FAILED_RETRYABLE' AND r.updated_at<=clock_timestamp()-interval '2 seconds')
                )
                ORDER BY r.updated_at,r.run_id LIMIT 1
                """, UUID.class).stream().findFirst().orElse(null);
    }

    public IssuanceRun claimIssuance(UUID term, UUID token) {
        int resumed = jdbc.update("""
                UPDATE billing_finalization_runs SET status='PENDING',updated_at=clock_timestamp()
                WHERE term_id=? AND status='FAILED_RETRYABLE'
                    AND updated_at<=clock_timestamp()-interval '2 seconds'
                """, term);
        if (resumed == 1) setTermProgress(term, "PENDING", "VERIFIED");

        // Traverse the snapshot phases from the durable checkpoint, with the verified input still frozen.
        int loading = jdbc.update("""
                UPDATE billing_finalization_runs SET status='LOADING_SNAPSHOT'
                WHERE term_id=? AND status='PENDING' AND claim_token IS NULL
                """, term);
        if (loading == 1) {
            jdbc.update("UPDATE billing_finalization_runs SET status='SNAPSHOT_VERIFIED' WHERE term_id=?", term);
        }
        var claim = jdbc.query("""
                UPDATE billing_finalization_runs SET status='PROCESSING',claim_token=?,
                    lease_until=clock_timestamp()+interval '10 seconds',updated_at=clock_timestamp()
                WHERE term_id=? AND (
                    (status='SNAPSHOT_VERIFIED' AND claim_token IS NULL)
                    OR (status='PROCESSING' AND (lease_until IS NULL OR lease_until<=clock_timestamp()))
                )
                RETURNING run_id,closure_id
                """, (row, index) -> new IssuanceRun(row.getObject(1, UUID.class), term,
                        row.getObject(2, UUID.class), token), token, term).stream().findFirst().orElse(null);
        if (claim != null) setTermProgress(term, "PROCESSING", "VERIFIED");
        return claim;
    }

    public boolean locksCurrentIssuance(IssuanceRun claim) {
        // Read the lease after acquiring the row lock so a lock wait cannot make an expired claim current.
        return jdbc.query("""
                SELECT run_id FROM billing_finalization_runs
                WHERE run_id=? AND status='PROCESSING' AND claim_token=? FOR UPDATE
                """, (row, index) -> row.getObject(1, UUID.class), claim.id(), claim.token()).size() == 1
                && Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT lease_until>clock_timestamp() FROM billing_finalization_runs WHERE run_id=?
                        """, Boolean.class, claim.id()));
    }

    public void releaseIssuance(IssuanceRun claim) {
        jdbc.update("""
                UPDATE billing_finalization_runs SET claim_token=NULL,lease_until=NULL,last_error_code=NULL,
                    updated_at=clock_timestamp() WHERE run_id=?
                """, claim.id());
    }

    public boolean requiredOutcomesComplete(IssuanceRun claim) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT
                    NOT EXISTS (SELECT 1 FROM finalization_students WHERE run_id=? AND status='PENDING')
                    AND NOT EXISTS (
                        SELECT 1 FROM final_registration_snapshot f WHERE f.closure_id=?
                        AND NOT EXISTS (
                            SELECT 1 FROM finalization_students s
                            WHERE s.run_id=? AND s.student_id=f.student_id AND s.status='ISSUED'
                        )
                    )
                    AND NOT EXISTS (SELECT 1 FROM invoices WHERE term_id=? AND status='DRAFT')
                """, Boolean.class, claim.id(), claim.closure(), claim.id(), claim.term()));
    }

    public void completeIssuance(IssuanceRun claim) {
        jdbc.update("""
                UPDATE billing_finalization_runs SET status='SUCCESS',claim_token=NULL,lease_until=NULL,
                    last_error_code=NULL,updated_at=clock_timestamp(),completed_at=clock_timestamp()
                WHERE run_id=?
                """, claim.id());
        setTermProgress(claim.term(), "SUCCESS", "VERIFIED");
        auditRun(claim.id(), claim.term(), claim.closure(), "invoice-finalizer",
                "FINALIZATION_COMPLETED", "SUCCESS", null);
    }

    public void failIssuance(IssuanceRun claim, String code, boolean retryable) {
        failRun(claim.id(), claim.term(), claim.closure(), "invoice-finalizer", "VERIFIED", code, retryable);
    }

    public UUID lockPendingStudent(UUID run) {
        return jdbc.queryForList("""
                SELECT student_id FROM finalization_students WHERE run_id=? AND status='PENDING'
                ORDER BY student_id LIMIT 1 FOR UPDATE
                """, UUID.class, run).stream().findFirst().orElse(null);
    }

    public void recordStudentOutcome(IssuanceRun run, UUID student, UUID invoice, Outcome outcome) {
        int updated = jdbc.update("""
                UPDATE finalization_students SET status=?,invoice_id=?,updated_at=clock_timestamp()
                WHERE run_id=? AND student_id=? AND status='PENDING'
                """, outcome.name(), invoice, run.id(), student);
        if (updated != 1) throw new IllegalStateException("Billing student outcome was not recorded");
        jdbc.update("""
                UPDATE billing_finalization_runs
                SET issued_invoice_count=issued_invoice_count+?,
                    void_invoice_count=void_invoice_count+?,updated_at=clock_timestamp()
                WHERE run_id=?
                """, outcome == Outcome.ISSUED ? 1 : 0, outcome == Outcome.VOID ? 1 : 0, run.id());
    }

    public void auditStudentOutcome(IssuanceRun run, UUID term, UUID student, UUID invoice, Outcome outcome) {
        int inserted = jdbc.update("""
                INSERT INTO audit_records(audit_id,actor_issuer,actor_subject,action,resource_id,correlation_id,outcome,metadata)
                VALUES (?,'urn:sdu:billing','invoice-finalizer',?,?,?,'SUCCESS',
                    jsonb_build_object('runId',?::uuid,'termId',?::uuid,'closureId',?::uuid,'studentId',?::uuid))
                """, UUID.randomUUID(), outcome.action, invoice == null ? run.id() : invoice, run.id(),
                run.id(), term, run.closure(), student);
        if (inserted != 1) throw new IllegalStateException("Billing issuance audit was not recorded");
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
        failRun(claim.runId(), claim.termId(), claim.closureId(), "snapshot-loader", "LOADING", code, retryable);
    }

    private void failRun(UUID run, UUID term, UUID closure, String actor, String snapshotStatus,
            String code, boolean retryable) {
        String status = retryable ? "FAILED_RETRYABLE" : "FAILED_NONRETRYABLE";
        auditRun(run, term, closure, actor, "FINALIZATION_FAILED", status, code);
        jdbc.update("""
                UPDATE billing_finalization_runs
                SET status=?,claim_token=NULL,lease_until=NULL,last_error_code=?,updated_at=clock_timestamp()
                WHERE run_id=?
                """, status, code, run);
        setTermProgress(term, status, snapshotStatus);
    }

    private void auditRun(UUID run, UUID term, UUID closure, String actor, String action, String outcome, String reason) {
        jdbc.update("""
                INSERT INTO audit_records(audit_id,actor_issuer,actor_subject,action,resource_id,correlation_id,
                    outcome,reason,metadata)
                VALUES (?,'urn:sdu:billing',?,?,?,?,?,?,jsonb_build_object('termId',?::uuid,'closureId',?::uuid))
                """, UUID.randomUUID(), actor, action, run, run, outcome, reason, term, closure);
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

    public record IssuanceRun(UUID id, UUID term, UUID closure, UUID token) {}

    public enum Outcome {
        ISSUED("FINALIZATION_INVOICE_ISSUED"),
        VOID("FINALIZATION_INVOICE_VOIDED"),
        NO_INVOICE("FINALIZATION_STUDENT_NO_INVOICE");

        private final String action;

        Outcome(String action) {
            this.action = action;
        }
    }
}
