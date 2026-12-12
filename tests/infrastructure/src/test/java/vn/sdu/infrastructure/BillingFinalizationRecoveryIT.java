package vn.sdu.infrastructure;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;
import static vn.sdu.infrastructure.BillingReadIT.call;
import static vn.sdu.infrastructure.BillingReadIT.expect;

class BillingFinalizationRecoveryIT {
    private static final long PRICE = 450_000;
    private static final Map<UUID, Input> INPUTS = new ConcurrentHashMap<>();
    @TempDir static Path temp;
    private static BillingInboxFixture fixture;
    private static HttpServer authority;
    private static URI billing;
    private static String finance;

    @BeforeAll
    static void start() throws Exception {
        fixture = new BillingInboxFixture(temp);
        fixture.start();
        authority = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        authority.createContext("/internal/v1/terms/", request -> {
            try (request) {
                String[] path = request.getRequestURI().getPath().split("/");
                var input = INPUTS.get(UUID.fromString(path[4]));
                if (input == null) {
                    request.sendResponseHeaders(404, -1);
                    return;
                }
                var body = path[5].equals("registration-status") ? input.lifecycle() : input.page();
                byte[] bytes = JSON.writeValueAsBytes(body);
                request.getResponseHeaders().set("Content-Type", "application/json");
                request.sendResponseHeaders(200, bytes.length);
                request.getResponseBody().write(bytes);
            }
        });
        authority.start();
        billing = fixture.launch("http://127.0.0.1:" + authority.getAddress().getPort()).origin();
        finance = fixture.apps.foundation().financeAdminToken();
    }

    @AfterAll
    static void stop() throws Exception {
        if (authority != null) authority.stop(0);
        if (fixture != null) fixture.close();
    }

    @Test
    void completesEmptyRunAndLateCancelBeforeCreateCannotCreatePayableInvoice() throws Exception {
        UUID term = UUID.randomUUID();
        UUID run = freeze(term, List.of());
        try (var worker = issue()) {
            awaitStatus(run, "SUCCESS");
            var status = expect(call(billing, "GET", "/api/v1/admin/terms/" + term + "/finalization-status",
                    finance, null, null), 200);
            assertEquals(run.toString(), status.required("runId").asString());
            assertEquals("SUCCESS", status.required("status").asString());
            assertEquals(0, status.required("issuedInvoiceCount").asInt());
            assertEquals(0, status.required("voidInvoiceCount").asInt());
            assertTrue(status.required("lastErrorCode").isNull());
            assertFalse(status.required("completedAt").isNull());
            var created = registration(term, UUID.randomUUID(), 3);
            consume(event(CANCEL, cancel(created)));
            consume(event(CREATE, created));
            assertEquals(0, fixture.number("SELECT count(*) FROM invoices WHERE term_id=?", term));
            assertEquals(0, fixture.number("SELECT count(*) FROM finalization_students WHERE run_id=?", run));
            assertEquals(0, fixture.number("SELECT count(*) FROM outbox_events WHERE correlation_id=?", run));
            assertEquals(run, request(term));
            assertEquals(1, fixture.number("""
                    SELECT count(*) FROM audit_records
                    WHERE resource_id=? AND action='FINALIZATION_COMPLETED' AND outcome='SUCCESS'
                    """, run));
        }
    }

    @Test
    void restartsAfterCommittedSubsetAndReclaimsExpiredProcessingLease() throws Exception {
        UUID term = UUID.randomUUID();
        UUID first = new UUID(0, 1), second = new UUID(0, 2);
        var firstRegistration = registration(term, first, 3);
        UUID run = freeze(term, List.of(firstRegistration, registration(term, second, 4)));
        fixture.execute("CREATE SEQUENCE paused_issuance");
        fixture.execute("GRANT USAGE ON SEQUENCE paused_issuance TO billing_runtime");
        fixture.execute("""
                CREATE FUNCTION pause_second_issuance() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.run_id = '%s'::uuid AND NEW.student_id = '%s'::uuid AND NEW.status = 'ISSUED' THEN
                        PERFORM nextval('paused_issuance');
                        PERFORM pg_sleep(10);
                    END IF;
                    RETURN NEW;
                END $$;
                """.formatted(run, second));
        fixture.execute("""
                CREATE TRIGGER pause_second_issuance BEFORE UPDATE ON finalization_students
                FOR EACH ROW EXECUTE FUNCTION pause_second_issuance()
                """);
        UUID oldToken;
        Object firstEffects;
        try (var worker = issue()) {
            await("second issuance inside the uncommitted outcome write",
                    () -> Boolean.TRUE.equals(fixture.scalar("SELECT is_called FROM paused_issuance")));
            oldToken = (UUID) fixture.scalar("SELECT claim_token FROM billing_finalization_runs WHERE run_id=?", run);
            assertNotNull(oldToken);
            firstEffects = issuedEffects(run, first);
            assertNotNull(firstEffects);
            assertNull(issuedEffects(run, second));
            assertEquals("PROCESSING", fixture.scalar("SELECT status FROM billing_finalization_runs WHERE run_id=?", run));
            assertTrue(worker.process().destroyForcibly().waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            fixture.execute("DROP TRIGGER pause_second_issuance ON finalization_students");
            fixture.execute("DROP FUNCTION pause_second_issuance()");
            fixture.execute("DROP SEQUENCE paused_issuance");
        }
        var issued = JSON.readTree(assertInstanceOf(String.class, firstEffects));
        UUID firstInvoice = id(issued.required("event").required("data"), "invoiceId");
        var payment = expect(BillingPaymentIT.pay(billing, firstInvoice, finance, UUID.randomUUID().toString(), "{}"), 201);
        var paid = JSON.readTree(assertInstanceOf(String.class, issuedEffects(run, first)));
        assertEquals("PAID", paid.required("invoice").required("status").asString());
        for (String field : List.of("line", "event", "audit")) assertEquals(issued.required(field), paid.required(field));
        assertEquals(issued.required("invoice").required("amount_vnd"), paid.required("invoice").required("amount_vnd"));

        // Leave a future lease to give the replacement process a deterministic opportunity to contend.
        fixture.execute("UPDATE billing_finalization_runs SET lease_until=clock_timestamp()+interval '1 minute' WHERE run_id=?", run);
        try (var worker = issue()) {
            assertEquals(oldToken, fixture.scalar("SELECT claim_token FROM billing_finalization_runs WHERE run_id=?", run));
            assertNull(issuedEffects(run, second));
            fixture.execute("UPDATE billing_finalization_runs SET lease_until=clock_timestamp()-interval '1 second' WHERE run_id=?", run);
            awaitStatus(run, "SUCCESS");
            consume(event(CANCEL, cancel(firstRegistration)));
            assertEquals(paid, JSON.readTree(assertInstanceOf(String.class, issuedEffects(run, first))));
            assertEquals(1, fixture.number("SELECT count(*) FROM payments WHERE invoice_id=? AND payment_id=?",
                    firstInvoice, id(payment, "paymentId")));
            assertNotNull(issuedEffects(run, second));
            assertEquals(2, fixture.number("SELECT issued_invoice_count FROM billing_finalization_runs WHERE run_id=?", run));
            assertEquals(2, fixture.number("SELECT count(*) FROM outbox_events WHERE correlation_id=?", run));
            assertEquals(2, fixture.number("""
                    SELECT count(*) FROM audit_records WHERE correlation_id=? AND action='FINALIZATION_INVOICE_ISSUED'
                    """, run));
            assertNull(fixture.scalar("SELECT claim_token FROM billing_finalization_runs WHERE run_id=?", run));
            assertEquals("VERIFIED", fixture.scalar("SELECT snapshot_status FROM billing_term_state WHERE term_id=?", term));
        }
    }

    @Test
    void retriesMandatoryAuditFailureOnTheSameVerifiedRunAfterBackoff() throws Exception {
        UUID term = UUID.randomUUID(), student = UUID.randomUUID();
        UUID run = freeze(term, List.of(registration(term, student, 3)));
        fixture.execute("""
                CREATE FUNCTION reject_recovery_audit() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.correlation_id = '%s'::uuid AND NEW.action = 'FINALIZATION_INVOICE_ISSUED' THEN
                        RAISE EXCEPTION 'forced transient audit failure' USING ERRCODE='40001';
                    END IF;
                    RETURN NEW;
                END $$;
                """.formatted(run));
        fixture.execute("""
                CREATE TRIGGER reject_recovery_audit BEFORE INSERT ON audit_records
                FOR EACH ROW EXECUTE FUNCTION reject_recovery_audit()
                """);
        try (var worker = issue()) {
            try {
                awaitStatus(run, "FAILED_RETRYABLE");
                assertEquals("PENDING", fixture.scalar(
                        "SELECT status FROM finalization_students WHERE run_id=? AND student_id=?", run, student));
                assertEquals(0, fixture.number("SELECT count(*) FROM invoices WHERE term_id=?", term));
                assertEquals(0, fixture.number("SELECT count(*) FROM outbox_events WHERE correlation_id=?", run));
                assertNull(fixture.scalar("SELECT completed_at FROM billing_finalization_runs WHERE run_id=?", run));
                assertEquals("VERIFIED", fixture.scalar("SELECT snapshot_status FROM billing_term_state WHERE term_id=?", term));
                assertEquals(1, fixture.number("""
                        SELECT count(*) FROM audit_records WHERE resource_id=? AND action='FINALIZATION_FAILED'
                        AND outcome='FAILED_RETRYABLE'
                        """, run));
            } finally {
                fixture.execute("DROP TRIGGER reject_recovery_audit ON audit_records");
                fixture.execute("DROP FUNCTION reject_recovery_audit()");
            }
            awaitStatus(run, "SUCCESS");
            assertEquals(1, fixture.number("""
                    SELECT count(*) FROM audit_records success JOIN audit_records failure USING (resource_id)
                    WHERE success.resource_id=? AND success.action='FINALIZATION_COMPLETED'
                        AND failure.action='FINALIZATION_FAILED'
                        AND success.created_at>=failure.created_at+interval '2 seconds'
                    """, run));
            assertNotNull(issuedEffects(run, student));
            assertEquals(run, request(term));
        }
    }

    @Test
    void staleWorkerCannotApplyAfterItsTokenIsReplaced() throws Exception {
        UUID term = UUID.randomUUID(), student = UUID.randomUUID(), replacement = UUID.randomUUID();
        UUID run = freeze(term, List.of(registration(term, student, 3)));
        fixture.execute("""
                CREATE FUNCTION replace_issuance_token() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.run_id='%s'::uuid AND OLD.status='SNAPSHOT_VERIFIED' AND NEW.status='PROCESSING' THEN
                        NEW.claim_token := '%s'::uuid;
                        NEW.lease_until := clock_timestamp() + interval '1 minute';
                    END IF;
                    RETURN NEW;
                END $$;
                """.formatted(run, replacement));
        fixture.execute("""
                CREATE TRIGGER replace_issuance_token BEFORE UPDATE ON billing_finalization_runs
                FOR EACH ROW EXECUTE FUNCTION replace_issuance_token()
                """);
        try (var worker = issue()) {
            try {
                await("replacement token committed", () -> replacement.equals(fixture.scalar(
                        "SELECT claim_token FROM billing_finalization_runs WHERE run_id=?", run)));
                // A second run completing demonstrates the stale call has returned to the scheduler.
                UUID empty = requestWithSnapshot(UUID.randomUUID(), List.of());
                awaitStatus(empty, "SUCCESS");
                assertEquals(1, fixture.number("""
                        SELECT count(*) FROM audit_records
                        WHERE resource_id=? AND action='FINALIZATION_SNAPSHOT_VERIFIED' AND outcome='SUCCESS'
                        """, empty));
                assertEquals("PENDING", fixture.scalar(
                        "SELECT status FROM finalization_students WHERE run_id=?", run));
                assertEquals(replacement, fixture.scalar(
                        "SELECT claim_token FROM billing_finalization_runs WHERE run_id=?", run));
                assertEquals(0, fixture.number("SELECT count(*) FROM invoices WHERE term_id=?", term));
            } finally {
                fixture.execute("DROP TRIGGER replace_issuance_token ON billing_finalization_runs");
                fixture.execute("DROP FUNCTION replace_issuance_token()");
            }
            fixture.execute("UPDATE billing_finalization_runs SET lease_until=clock_timestamp()-interval '1 second' WHERE run_id=?", run);
            awaitStatus(run, "SUCCESS");
            assertNotNull(issuedEffects(run, student));
        }
    }

    @Test
    void blocksMissingRequiredOutcomeUntilAuditedRepairOfTheSameRun() throws Exception {
        UUID term = UUID.randomUUID(), student = UUID.randomUUID();
        UUID run = freeze(term, List.of(registration(term, student, 2)));
        fixture.execute("DELETE FROM finalization_students WHERE run_id=? AND student_id=?", run, student);
        try (var worker = issue()) {
            awaitStatus(run, "FAILED_NONRETRYABLE");
            assertEquals("SNAPSHOT_CONFLICT", fixture.scalar(
                    "SELECT last_error_code FROM billing_finalization_runs WHERE run_id=?", run));
            assertNull(fixture.scalar("SELECT completed_at FROM billing_finalization_runs WHERE run_id=?", run));
            assertEquals(0, fixture.number("SELECT count(*) FROM invoices WHERE term_id=?", term));
            assertEquals(run, request(term));
            assertEquals("FAILED_NONRETRYABLE", fixture.scalar(
                    "SELECT status FROM billing_finalization_runs WHERE run_id=?", run));
            assertEquals(1, fixture.number("""
                    SELECT count(*) FROM audit_records WHERE resource_id=? AND action='FINALIZATION_FAILED'
                    AND outcome='FAILED_NONRETRYABLE'
                    """, run));

            try (var db = fixture.apps.connection("billing")) {
                db.setAutoCommit(false);
                try (var repair = db.createStatement()) {
                    repair.execute("SELECT term_id FROM billing_term_state WHERE term_id='" + term + "' FOR UPDATE");
                    repair.execute("SELECT run_id FROM billing_finalization_runs WHERE run_id='" + run + "' FOR UPDATE");
                    assertEquals(1, repair.executeUpdate("""
                            INSERT INTO finalization_students(run_id,student_id,status)
                            SELECT r.run_id,s.student_id,'PENDING'
                            FROM billing_finalization_runs r JOIN final_registration_snapshot s USING (closure_id,term_id)
                            WHERE r.run_id='%s' AND s.student_id='%s' AND r.status='FAILED_NONRETRYABLE'
                            """.formatted(run, student)));
                    assertEquals(1, repair.executeUpdate("""
                            INSERT INTO audit_records(audit_id,actor_issuer,actor_subject,action,resource_id,
                                correlation_id,outcome,reason)
                            VALUES (gen_random_uuid(),'urn:sdu:maintenance','recovery-test','FINALIZATION_REMEDIATED',
                                '%s','%s','SUCCESS','approved repair from verified snapshot')
                            """.formatted(run, run)));
                    assertEquals(1, repair.executeUpdate("""
                            UPDATE billing_finalization_runs SET status='PENDING',updated_at=clock_timestamp()
                            WHERE run_id='%s' AND status='FAILED_NONRETRYABLE' AND claim_token IS NULL
                            """.formatted(run)));
                    assertEquals(1, repair.executeUpdate("""
                            UPDATE billing_term_state SET finalization_status='PENDING'
                            WHERE term_id='%s' AND snapshot_status='VERIFIED'
                            """.formatted(term)));
                }
                db.commit();
            }
            awaitStatus(run, "SUCCESS");
            assertNotNull(issuedEffects(run, student));
            assertEquals(1, fixture.number("""
                    SELECT count(*) FROM audit_records WHERE resource_id=? AND action='FINALIZATION_REMEDIATED'
                    """, run));
        }
    }

    private static Object issuedEffects(UUID run, UUID student) throws Exception {
        return fixture.scalar("""
                SELECT jsonb_build_object('invoice',to_jsonb(i),'line',to_jsonb(l),'event',o.payload,'audit',to_jsonb(a))::text
                FROM finalization_students s JOIN invoices i USING (invoice_id) JOIN invoice_lines l USING (invoice_id)
                JOIN outbox_events o ON o.aggregate_id=i.invoice_id AND o.event_type='InvoiceIssued.v1'
                JOIN audit_records a ON a.resource_id=i.invoice_id AND a.action='FINALIZATION_INVOICE_ISSUED'
                WHERE s.run_id=? AND s.student_id=? AND s.status='ISSUED'
                """, run, student);
    }

    private static UUID freeze(UUID term, List<ObjectNode> registrations) throws Exception {
        UUID run = requestWithSnapshot(term, registrations);
        awaitStatus(run, "SNAPSHOT_VERIFIED");
        return run;
    }

    private static UUID requestWithSnapshot(UUID term, List<ObjectNode> registrations) throws Exception {
        UUID fee = fixture.policy(term, PRICE);
        var ordered = registrations.stream().map(registration -> {
            var row = registration.deepCopy();
            row.remove(List.of("status", "enrollmentPairVersion", "registeredAt", "cancelledAt"));
            return row;
        }).sorted(Comparator.comparing(row -> row.required("registrationId").asString())).toList();
        var lifecycle = lifecycle(term, fee, true, 4, PRICE);
        lifecycle.remove(List.of("termVersion", "unitPriceVnd", "readyAt", "openedAt"));
        lifecycle.put("version", 4).put("registrationCount", ordered.size())
                .put("snapshotHash", BillingSnapshotIT.hash(ordered));
        var page = JSON.createObjectNode().put("termId", term.toString())
                .put("closureId", lifecycle.required("closureId").asString())
                .put("totalRegistrations", ordered.size()).putNull("nextCursor");
        page.putArray("items").addAll(ordered);
        INPUTS.put(term, new Input(lifecycle, page));
        return request(term);
    }

    private static UUID request(UUID term) throws Exception {
        return UUID.fromString(expect(call(billing, "POST", "/api/v1/admin/terms/" + term + "/finalize-invoices",
                finance, "{}", null), 202).required("runId").asString());
    }

    private static void consume(ObjectNode event) throws Exception {
        fixture.publish(event);
        fixture.awaitReceipt(event);
    }

    private static void awaitStatus(UUID run, String status) throws Exception {
        await("run " + run + " in " + status, () -> status.equals(fixture.scalar(
                "SELECT status FROM billing_finalization_runs WHERE run_id=?", run)));
    }

    private static S1Applications.Application issue() throws Exception {
        return fixture.apps.launch("billing", Map.of("SDU_BILLING_FINALIZATION_WORKER_ENABLED", "false",
                "SDU_BILLING_ISSUANCE_ENABLED", "true"));
    }

    private record Input(ObjectNode lifecycle, ObjectNode page) {}
}
