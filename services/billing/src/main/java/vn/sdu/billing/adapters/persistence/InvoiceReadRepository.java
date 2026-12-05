package vn.sdu.billing.adapters.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public final class InvoiceReadRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public InvoiceReadRepository(DataSource dataSource) {
        jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    public Ownership ownership(UUID invoiceId) {
        return jdbc.query("""
                SELECT i.invoice_id,i.student_id,i.term_id,i.status,p.payment_id,i.updated_at,i.paid_at
                FROM invoices i LEFT JOIN payments p ON p.invoice_id=i.invoice_id
                WHERE i.invoice_id=:invoiceId
                """, new MapSqlParameterSource("invoiceId", invoiceId), (row, index) ->
                new Ownership(row.getObject("invoice_id", UUID.class), row.getObject("student_id", UUID.class),
                        row.getObject("term_id", UUID.class), row.getString("status"),
                        row.getObject("payment_id", UUID.class), utc(row, "updated_at"), utc(row, "paid_at")))
                .stream().findFirst().orElse(null);
    }

    public Page list(UUID student, UUID term, String status, long page, int size) {
        var parameters = new MapSqlParameterSource().addValue("student", student).addValue("term", term)
                .addValue("status", status).addValue("offset", Math.multiplyExact(page, size)).addValue("size", size);
        ResultSetExtractor<Page> result = rows -> readPage(rows, page, size);
        // A single PostgreSQL statement gives the page, line details, and count one read snapshot.
        return jdbc.query("""
                WITH matching AS (
                    SELECT invoice_id,student_id,term_id,status,currency,total_credits,amount_vnd,due_at,issued_at,paid_at,version
                    FROM invoices WHERE (CAST(:student AS uuid) IS NULL OR student_id=CAST(:student AS uuid))
                        AND (CAST(:term AS uuid) IS NULL OR term_id=CAST(:term AS uuid))
                        AND (CAST(:status AS varchar) IS NULL OR status=CAST(:status AS varchar))
                ), selected AS (
                    SELECT * FROM matching ORDER BY invoice_id LIMIT :size OFFSET :offset
                )
                SELECT (SELECT count(*) FROM matching) AS count,i.*,l.registration_id,l.course_id,l.course_code,
                    l.section_id,l.credits,l.unit_price_vnd,l.line_amount_vnd
                FROM (VALUES (1)) AS metadata(anchor)
                LEFT JOIN selected i ON true LEFT JOIN invoice_lines l ON l.invoice_id=i.invoice_id
                ORDER BY i.invoice_id,l.registration_id
                """, parameters, result);
    }

    private static Page readPage(ResultSet rows, long page, int size) throws SQLException {
        if (!rows.next()) throw new SQLException("Invoice list query returned no page metadata");
        long count = rows.getLong("count");
        var items = new ArrayList<Invoice>();
        Invoice invoice = null;
        do {
            UUID id = rows.getObject("invoice_id", UUID.class);
            if (id == null) continue;
            if (invoice == null || !invoice.invoiceId().equals(id)) {
                invoice = new Invoice(id, rows.getObject("student_id", UUID.class), rows.getObject("term_id", UUID.class),
                        rows.getString("status"), rows.getString("currency"), rows.getInt("total_credits"),
                        rows.getLong("amount_vnd"), utc(rows, "due_at"), utc(rows, "issued_at"), utc(rows, "paid_at"),
                        rows.getLong("version"), new ArrayList<>());
                items.add(invoice);
            }
            UUID registration = rows.getObject("registration_id", UUID.class);
            if (registration != null) {
                invoice.lines().add(new Line(registration, rows.getObject("course_id", UUID.class), rows.getString("course_code"),
                        rows.getObject("section_id", UUID.class), rows.getInt("credits"), rows.getLong("unit_price_vnd"),
                        rows.getLong("line_amount_vnd")));
            }
        } while (rows.next());
        long pages = count == 0 ? 0 : (count - 1) / size + 1;
        return new Page(items, page, size, count, pages);
    }

    private static String utc(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant().toString();
    }

    public record Page(List<Invoice> items, long page, int size, long totalElements, long totalPages) {}

    public record Ownership(UUID invoiceId, UUID studentId, UUID termId, String status,
                            UUID paymentId, String updatedAt, String paidAt) {}

    public record Invoice(UUID invoiceId, UUID studentId, UUID termId, String status, String currency, int totalCredits,
                          long amountVnd, String dueAt, String issuedAt, String paidAt, long version, List<Line> lines) {}

    public record Line(UUID registrationId, UUID courseId, String courseCode, UUID sectionId, int credits,
                       long unitPriceVnd, long lineAmountVnd) {}
}
