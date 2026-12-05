package vn.sdu.billing.adapters.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.billing.application.BillingFailure;

public final class PaymentRepository {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String RESPONSE_COLUMNS = "response_status, response_body::text, response_headers::text";
    private final JdbcTemplate jdbc;

    public PaymentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void limits() {
        jdbc.execute("SET LOCAL lock_timeout = '1s'");
        jdbc.execute("SET LOCAL statement_timeout = '3s'");
    }

    public Stored find(Identity identity) {
        return jdbc.query("""
                SELECT request_hash,
                """ + RESPONSE_COLUMNS + """
                 FROM idempotency_requests
                WHERE principal_issuer=? AND principal_subject=? AND http_method=? AND resource_path=?
                    AND idempotency_key=? AND response_status IS NOT NULL
                """, (row, index) -> new Stored(row.getString(1), response(row, 2)), identity.issuer(),
                identity.subject(), identity.method(), identity.path(), identity.key()).stream().findFirst().orElse(null);
    }

    public UUID claim(Identity identity, String hash) {
        try {
            return jdbc.query("""
                    INSERT INTO idempotency_requests(request_id,principal_issuer,principal_subject,http_method,
                        resource_path,idempotency_key,request_hash) VALUES (?,?,?,?,?,?,?)
                    ON CONFLICT (principal_issuer,principal_subject,http_method,resource_path,idempotency_key)
                    DO NOTHING RETURNING request_id
                    """, (row, index) -> row.getObject(1, UUID.class), UUID.randomUUID(), identity.issuer(),
                    identity.subject(), identity.method(), identity.path(), identity.key(), hash)
                    .stream().findFirst().orElse(null);
        } catch (DataAccessException failure) {
            if (NestedExceptionUtils.getMostSpecificCause(failure) instanceof SQLException sql
                    && ("55P03".equals(sql.getSQLState()) || "57014".equals(sql.getSQLState()))) {
                throw BillingFailure.REQUEST_IN_PROGRESS.rejection();
            }
            throw failure;
        }
    }

    public Invoice lockInvoice(UUID invoice) {
        return jdbc.query("""
                SELECT student_id,term_id,closure_id,fee_policy_id,status,total_credits,amount_vnd,currency,due_at,issued_at
                FROM invoices WHERE invoice_id=? FOR UPDATE
                """, (row, index) -> new Invoice(invoice, row.getObject("student_id", UUID.class),
                row.getObject("term_id", UUID.class), row.getObject("closure_id", UUID.class),
                row.getObject("fee_policy_id", UUID.class), row.getString("status"), row.getInt("total_credits"),
                row.getLong("amount_vnd"), row.getString("currency"), row.getObject("due_at", OffsetDateTime.class),
                row.getObject("issued_at", OffsetDateTime.class)), invoice).stream().findFirst().orElse(null);
    }

    public OffsetDateTime insertPayment(UUID payment, Invoice invoice, String recordedBy) {
        return jdbc.queryForObject("""
                INSERT INTO payments(payment_id,invoice_id,student_id,term_id,amount_vnd,currency,payment_method,
                    recorded_by,paid_at)
                VALUES (?,?,?,?,?,?,'SIMULATED',?,clock_timestamp()) RETURNING paid_at
                """, (row, index) -> row.getObject(1, OffsetDateTime.class), payment, invoice.id(), invoice.studentId(),
                invoice.termId(), invoice.amountVnd(), invoice.currency(), recordedBy);
    }

    public long markPaid(UUID invoice, OffsetDateTime paidAt) {
        return jdbc.queryForObject("""
                UPDATE invoices SET status='PAID',version=version+1,paid_at=?,updated_at=?
                WHERE invoice_id=? AND status='ISSUED' RETURNING version
                """, Long.class, paidAt, paidAt, invoice);
    }

    public Response complete(UUID claim, UUID payment, int status, String body, Map<String, String> headers) {
        return jdbc.queryForObject("""
                UPDATE idempotency_requests SET resource_id=?,response_status=?,
                    response_body=?::jsonb,response_headers=?::jsonb
                WHERE request_id=? AND response_status IS NULL RETURNING
                """ + RESPONSE_COLUMNS, (row, index) -> response(row, 1), payment, status, body,
                JSON.writeValueAsString(headers), claim);
    }

    private static Response response(ResultSet row, int start) throws SQLException {
        return new Response(row.getInt(start), row.getString(start + 1),
                JSON.readValue(row.getString(start + 2), new TypeReference<>() {}));
    }

    public record Identity(String issuer, String subject, String method, String path, String key) {}

    public record Stored(String hash, Response response) {}

    public record Response(int status, String body, Map<String, String> headers) {}

    public record Invoice(UUID id, UUID studentId, UUID termId, UUID closureId, UUID feePolicyId,
                          String status, int credits, long amountVnd, String currency, OffsetDateTime dueAt,
                          OffsetDateTime issuedAt) {}
}
