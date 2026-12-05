package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class BillingPaymentSchemaIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final Path MIGRATIONS = ROOT.resolve("services/billing/src/main/resources/db/migration");
    private static final String V6 = "V6__billing_payment.sql";

    @TempDir Path secrets;

    @Test
    void upgradesIssuedInvoicesAndEnforcesPaymentAndClaimIntegrity() throws Exception {
        var database = new BillingSchemaDatabase(secrets);
        try (var postgres = database.postgres()) {
            postgres.start();
            var previous = database.flyway(postgres, MIGRATIONS, "5");
            assertEquals(5, previous.migrate().migrationsExecuted);
            UUID invoice = UUID.randomUUID(), term = UUID.randomUUID(), student = UUID.randomUUID();
            try (var db = database.connect(postgres, "billing_db", "billing_runtime")) {
                issue(db, invoice, term, student);
            }
            var current = database.flyway(postgres, MIGRATIONS, "latest");
            assertEquals(1, current.migrate().migrationsExecuted);
            current.validate();
            assertEquals(0, current.migrate().migrationsExecuted);
            assertEquals(-1, Files.mismatch(MIGRATIONS.resolve(V6), ROOT.resolve("reference-migrations/billing").resolve(V6)));

            UUID payment = UUID.randomUUID();
            try (var db = database.connect(postgres, "billing_db", "billing_runtime")) {
                assertState("23503", () -> insertPayment(db, payment, UUID.randomUUID(), term, student));
                String path = "/api/v1/invoices/" + invoice + "/simulate-payment";
                db.setAutoCommit(false);
                UUID claim = claim(db, "issuer-a", "finance-a", "POST", path, "Key");
                assertState("23514", db::commit);
                db.rollback();
                claim = claim(db, "issuer-a", "finance-a", "POST", path, "Key");
                execute(db, "UPDATE idempotency_requests SET response_status=201,response_body='{}' WHERE request_id=?", claim);
                assertState("23514", db::commit);
                db.rollback();
                claim = claim(db, "issuer-a", "finance-a", "POST", path, "Key");
                insertPayment(db, payment, invoice, term, student);
                execute(db, """
                        UPDATE invoices SET status='PAID',version=version+1,
                            paid_at='2026-12-06T08:00:00Z',updated_at='2026-12-06T08:00:00Z'
                        WHERE invoice_id=?
                        """, invoice);
                complete(db, claim, payment);
                db.commit();
                db.setAutoCommit(true);
                assertState("23505", () -> insertPayment(db, UUID.randomUUID(), invoice, term, student));
                assertState("42501", () -> execute(db, "UPDATE payments SET amount_vnd=2"));
                assertState("42501", () -> execute(db, "DELETE FROM payments"));
                assertState("42501", () -> execute(db, "DELETE FROM idempotency_requests"));
                assertState("23505", () -> claim(db, "issuer-a", "finance-a", "POST", path, "Key"));
                try (var statement = db.prepareStatement("""
                        SELECT resource_id, request_hash, response_status, response_body->>'invoiceId',
                               response_headers->>'Content-Type', expires_at
                        FROM idempotency_requests WHERE request_id=?
                        """)) {
                    statement.setObject(1, claim);
                    try (var rows = statement.executeQuery()) {
                        assertTrue(rows.next());
                        assertEquals(payment, rows.getObject(1));
                        assertEquals("a".repeat(64), rows.getString(2));
                        assertEquals(201, rows.getInt(3));
                        assertEquals(invoice.toString(), rows.getString(4));
                        assertEquals("application/json", rows.getString(5));
                        assertNull(rows.getObject(6));
                    }
                }
                db.setAutoCommit(false);
                claim(db, "issuer-b", "finance-a", "POST", path, "Key");
                claim(db, "issuer-a", "finance-b", "POST", path, "Key");
                claim(db, "issuer-a", "finance-a", "PUT", path, "Key");
                claim(db, "issuer-a", "finance-a", "POST", path.replace(invoice.toString(), UUID.randomUUID().toString()), "Key");
                claim(db, "issuer-a", "finance-a", "POST", path, "key");
                assertState("23514", db::commit);
                db.rollback();
            }
            try (var owner = database.connect(postgres, "billing_db", "billing_migration")) {
                assertState("23514", () -> execute(owner, "UPDATE payments SET amount_vnd=2"));
                assertState("23514", () -> execute(owner, "DELETE FROM payments"));
            }
        }
    }

    static void issue(Connection db, UUID invoice, UUID term, UUID student) throws SQLException {
        seedInvoice(db, invoice, term, student, "ISSUED", "2026-12-31T00:00:00Z");
    }

    static void seedInvoice(Connection db, UUID invoice, UUID term, UUID student, String status, String dueAt)
            throws SQLException {
        UUID closure = UUID.randomUUID(), policy = UUID.randomUUID();
        execute(db, """
                INSERT INTO billing_term_state(term_id,registration_status,registration_version,closure_id,
                    payment_due_at,lifecycle_data,snapshot_status)
                VALUES (?,'CLOSED',4,?,?::timestamptz,'{}','VERIFIED')
                """, term, closure, dueAt);
        execute(db, """
                INSERT INTO term_fee_policies(fee_policy_id,term_id,unit_price_vnd,currency,status,version,frozen_at)
                VALUES (?,?,450000,'VND','FROZEN',1,'2026-12-05T00:00:00Z')
                """, policy, term);
        execute(db, """
                INSERT INTO invoices(invoice_id,student_id,term_id,fee_policy_id,status,total_credits,
                    amount_vnd,currency,due_at,version)
                VALUES (?,?,?,?,'DRAFT',0,0,'VND',?::timestamptz,1)
                """, invoice, student, term, policy, dueAt);
        if ("DRAFT".equals(status)) return;
        if ("VOID".equals(status)) {
            execute(db, """
                    UPDATE invoices SET closure_id=?,status='VOID',version=2,voided_at='2026-12-05T02:01:00Z'
                    WHERE invoice_id=?
                    """, closure, invoice);
            return;
        }
        execute(db, """
                INSERT INTO invoice_lines(invoice_line_id,invoice_id,registration_id,section_id,course_id,
                    course_code,credits,fee_policy_id,unit_price_vnd,line_amount_vnd)
                VALUES (?,?,?,?,?,'DBI101',3,?,450000,1350000)
                """, UUID.randomUUID(), invoice, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), policy);
        execute(db, """
                UPDATE invoices SET closure_id=?,status='ISSUED',version=2,issued_at='2026-12-05T02:01:00Z',
                    total_credits=3,amount_vnd=1350000
                WHERE invoice_id=?
                """, closure, invoice);
    }

    private static void insertPayment(Connection db, UUID payment, UUID invoice, UUID term, UUID student) throws SQLException {
        execute(db, """
                INSERT INTO payments(payment_id,invoice_id,student_id,term_id,amount_vnd,currency,payment_method,
                    recorded_by,paid_at)
                VALUES (?,?,?,?,1350000,'VND','SIMULATED','finance-a','2026-12-06T08:00:00Z')
                """, payment, invoice, student, term);
    }

    private static UUID claim(Connection db, String issuer, String subject, String method, String path, String key)
            throws SQLException {
        UUID id = UUID.randomUUID();
        execute(db, """
                INSERT INTO idempotency_requests(request_id,principal_issuer,principal_subject,http_method,
                    resource_path,idempotency_key,request_hash) VALUES (?,?,?,?,?,?,?)
                """, id, issuer, subject, method, path, key, "a".repeat(64));
        return id;
    }

    private static void complete(Connection db, UUID claim, UUID payment) throws SQLException {
        execute(db, """
                UPDATE idempotency_requests
                SET resource_id=?,response_status=201,
                    response_body=jsonb_build_object('invoiceId', (SELECT invoice_id FROM payments WHERE payment_id=?)),
                    response_headers='{"Content-Type":"application/json"}'
                WHERE request_id=?
                """, payment, payment, claim);
    }

    private static void execute(Connection db, String sql, Object... parameters) throws SQLException {
        try (var query = db.prepareStatement(sql)) {
            for (int index = 0; index < parameters.length; index++) query.setObject(index + 1, parameters[index]);
            assertEquals(1, query.executeUpdate());
        }
    }

    private static void assertState(String state, org.junit.jupiter.api.function.Executable action) {
        assertEquals(state, assertThrows(SQLException.class, action).getSQLState());
    }
}
