package vn.sdu.billing.adapters.persistence;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

public final class DraftRepository {
    private final JdbcTemplate jdbc;

    public DraftRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long projectedCredits(UUID term, UUID student) {
        return jdbc.queryForObject("""
                SELECT COALESCE(sum(credits),0) FROM enrollment_projection WHERE term_id=? AND student_id=? AND status='ACTIVE'
                """, Long.class, term, student);
    }

    public List<Line> activeLines(UUID term, UUID student) {
        return jdbc.query("""
                SELECT registration_id,section_id,course_id,course_code,credits FROM enrollment_projection
                WHERE term_id=? AND student_id=? AND status='ACTIVE' ORDER BY registration_id
                """, (row, index) -> new Line(row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                row.getObject(3, UUID.class), row.getString(4), row.getInt(5)), term, student);
    }

    public void markPending(UUID term, UUID student) {
        jdbc.update("""
                INSERT INTO draft_reconciliation_pending(term_id,student_id) VALUES (?,?) ON CONFLICT DO NOTHING
                """, term, student);
    }

    public boolean pending(UUID term, UUID student) {
        return jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM draft_reconciliation_pending WHERE term_id=? AND student_id=?)
                """, Boolean.class, term, student);
    }

    public void resolvePending(UUID term, UUID student) {
        jdbc.update("DELETE FROM draft_reconciliation_pending WHERE term_id=? AND student_id=?", term, student);
    }

    public long pendingCount() {
        return jdbc.queryForObject("SELECT count(*) FROM draft_reconciliation_pending", Long.class);
    }

    public double oldestPendingSeconds() {
        return jdbc.queryForObject("""
                SELECT COALESCE(GREATEST(EXTRACT(EPOCH FROM clock_timestamp()-min(pending_since)),0),0)
                FROM draft_reconciliation_pending
                """, Double.class);
    }

    public Invoice lockInvoice(UUID term, UUID student) {
        return jdbc.query("""
                SELECT invoice_id,status,fee_policy_id,due_at FROM invoices WHERE term_id=? AND student_id=? FOR UPDATE
                """, (row, index) -> new Invoice(row.getObject(1, UUID.class), row.getString(2),
                row.getObject(3, UUID.class), row.getObject(4, java.time.OffsetDateTime.class).toInstant()), term, student)
                .stream().findFirst().orElse(null);
    }

    public UUID createInvoice(UUID term, UUID student, UUID policy, Instant due) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO invoices(invoice_id,student_id,term_id,fee_policy_id,status,total_credits,amount_vnd,currency,due_at,version)
                VALUES (?,?,?,?,'DRAFT',0,0,'VND',?,1)
                """, id, student, term, policy, due.atOffset(ZoneOffset.UTC));
        return id;
    }

    public void insertLine(UUID invoice, UUID policy, Line line, long unitPrice, long amount) {
        jdbc.update("""
                INSERT INTO invoice_lines(invoice_line_id,invoice_id,registration_id,section_id,course_id,course_code,
                    credits,fee_policy_id,unit_price_vnd,line_amount_vnd) VALUES (?,?,?,?,?,?,?,?,?,?)
                """, UUID.randomUUID(), invoice, line.registrationId(), line.sectionId(), line.courseId(), line.courseCode(),
                line.credits(), policy, unitPrice, amount);
    }

    public void clearLines(UUID invoice) {
        jdbc.update("DELETE FROM invoice_lines WHERE invoice_id=?", invoice);
    }

    public boolean removeLine(UUID invoice, UUID registration) {
        return jdbc.update("DELETE FROM invoice_lines WHERE invoice_id=? AND registration_id=?", invoice, registration) == 1;
    }

    public List<Amount> amounts(UUID invoice) {
        return jdbc.query("SELECT credits,line_amount_vnd FROM invoice_lines WHERE invoice_id=?",
                (row, index) -> new Amount(row.getInt(1), row.getLong(2)), invoice);
    }

    public void totals(UUID invoice, int credits, long amount, boolean created) {
        jdbc.update("""
                UPDATE invoices SET total_credits=?,amount_vnd=?,version=version+?,updated_at=clock_timestamp()
                WHERE invoice_id=? AND status='DRAFT'
                """, credits, amount, created ? 0 : 1, invoice);
    }

    public record Invoice(UUID id, String status, UUID policy, Instant dueAt) {}
    public record Line(UUID registrationId, UUID sectionId, UUID courseId, String courseCode, int credits) {}
    public record Amount(int credits, long amount) {}
}
