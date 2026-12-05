package vn.sdu.infrastructure;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.erdtman.jcs.JsonCanonicalizer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;
import static vn.sdu.infrastructure.BillingReadIT.call;
import static vn.sdu.infrastructure.BillingReadIT.expect;

class BillingIssuanceIT {
    private static final Map<UUID, Input> INPUTS = new ConcurrentHashMap<>();
    private static final String ISSUED = "FINALIZATION_INVOICE_ISSUED";
    private static final long PRICE = 431_237;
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
        billing = fixture.launch("http://127.0.0.1:" + authority.getAddress().getPort(),
                Map.of("SDU_BILLING_ISSUANCE_ENABLED", "false")).origin();
        finance = fixture.apps.foundation().financeAdminToken();
    }

    @AfterAll
    static void stop() throws Exception {
        if (authority != null) authority.stop(0);
        if (fixture != null) fixture.close();
    }

    @Test
    void issuesExactVerifiedRowsAtTheCreditCapEvenWhenDraftHasEqualTotalsAndProjectionIsPending() throws Exception {
        UUID term = UUID.randomUUID(), student = UUID.randomUUID(), fee = open(term);
        var same = registration(term, student, 6);
        consume(event(CREATE, same));
        var rows = new ArrayList<ObjectNode>(List.of(snapshotRow(same)));
        for (int i = 0; i < 3; i++) {
            consume(event(CREATE, registration(term, student, 6)));
            rows.add(snapshotRow(registration(term, student, 6)).put("courseCode", "AUTH" + i));
        }
        consume(event(CREATE, registration(term, student, 6)));
        assertEquals(1, fixture.number("SELECT count(*) FROM draft_reconciliation_pending WHERE term_id=?", term));
        UUID invoice = invoice(term, student);
        assertEquals(24 * PRICE, fixture.number("SELECT amount_vnd FROM invoices WHERE invoice_id=?", invoice));
        UUID snapshotOnly = UUID.randomUUID();
        var snapshot = new ArrayList<>(rows);
        snapshot.add(snapshotRow(registration(term, snapshotOnly, 2)));
        UUID run = freeze(term, fee, snapshot);
        var closure = id(INPUTS.get(term).lifecycle(), "closureId");

        try (var worker = issue()) {
            awaitOutcome(run, student, "ISSUED");
            awaitOutcome(run, snapshotOnly, "ISSUED");
            assertEquals(invoice, invoice(term, student));
            assertEquals(0, fixture.number("SELECT count(*) FROM draft_reconciliation_pending WHERE term_id=?", term));
            assertEquals(1, fixture.number("""
                    SELECT count(*) FROM invoices i WHERE invoice_id=? AND status='ISSUED'
                        AND closure_id=? AND fee_policy_id=? AND total_credits=24 AND amount_vnd=?
                        AND due_at=?::timestamptz AND issued_at IS NOT NULL AND paid_at IS NULL AND voided_at IS NULL
                    """, invoice, closure, fee, 24 * PRICE, DUE_AT));
            assertEquals(4, fixture.number("SELECT count(*) FROM invoice_lines WHERE invoice_id=?", invoice));
            for (var row : rows) {
                assertEquals(1, fixture.number("""
                        SELECT count(*) FROM invoice_lines WHERE invoice_id=? AND registration_id=? AND section_id=?
                            AND course_id=? AND course_code=? AND credits=6 AND fee_policy_id=?
                            AND unit_price_vnd=? AND line_amount_vnd=?
                        """, invoice, id(row, "registrationId"), id(row, "sectionId"), id(row, "courseId"),
                        row.required("courseCode").asString(), fee, PRICE, 6 * PRICE));
            }
            var issuedImage = image(invoice);
            assertIssuedEvent(invoice);
            assertIssuedEvent(invoice(term, snapshotOnly));
            assertEquals(2, fixture.number("SELECT issued_invoice_count FROM billing_finalization_runs WHERE run_id=?", run));
            consume(event(CREATE, registration(term, student, 3)));
            assertEquals(issuedImage, image(invoice));
            assertEquals(run, request(term));
            assertIssuedEvent(invoice);
            assertEquals("23514", assertThrows(SQLException.class, () -> fixture.execute(
                    "UPDATE invoices SET amount_vnd=amount_vnd-1 WHERE invoice_id=?", invoice)).getSQLState());
            assertEquals("23514", assertThrows(SQLException.class, () -> fixture.execute(
                    "UPDATE invoices SET status='DRAFT' WHERE invoice_id=?", invoice)).getSQLState());
            assertEquals("23514", assertThrows(SQLException.class, () -> fixture.execute(
                    "DELETE FROM invoice_lines WHERE invoice_id=?", invoice)).getSQLState());
        }
    }

    @Test
    void voidsLastCancelledDraftWhileAConcurrentLateCreateWaitsForTheTermLock() throws Exception {
        UUID term = UUID.randomUUID(), student = UUID.randomUUID(), fee = open(term);
        var registration = registration(term, student, 3);
        consume(event(CREATE, registration));
        consume(event(CANCEL, cancel(registration)));
        UUID invoice = invoice(term, student);
        assertEquals(0, fixture.number("SELECT amount_vnd FROM invoices WHERE invoice_id=?", invoice));
        UUID run = freeze(term, fee, List.of());
        var late = event(CREATE, registration(term, student, 4));

        try (var holder = fixture.apps.connection("billing")) {
            holder.setAutoCommit(false);
            try (var lock = holder.prepareStatement("SELECT term_id FROM billing_term_state WHERE term_id=? FOR UPDATE")) {
                lock.setObject(1, term);
                assertTrue(lock.executeQuery().next());
            }
            try (var worker = issue()) {
                try {
                    await("issuance waiting for the term row", () -> {
                        try (var query = holder.createStatement(); var rows = query.executeQuery("""
                                SELECT EXISTS (SELECT 1 FROM pg_locks WHERE NOT granted
                                    AND pg_backend_pid()=ANY(pg_blocking_pids(pid)))
                                """)) {
                            return rows.next() && rows.getBoolean(1);
                        }
                    });
                    fixture.publish(late);
                    await("late inbox transaction waiting for the term advisory lock", () -> fixture.number("""
                            SELECT count(*) FROM pg_locks WHERE NOT granted AND locktype='advisory'
                            AND ((classid::bigint << 32) | objid::bigint)=hashtextextended('sdu:billing:term:'||?::text,0)
                            """, term) > 0);
                } finally {
                    holder.commit();
                }
                awaitOutcome(run, student, "VOID");
                fixture.awaitReceipt(late);
                assertEquals(1, fixture.number("""
                        SELECT count(*) FROM invoices WHERE invoice_id=? AND status='VOID'
                            AND total_credits=0 AND amount_vnd=0 AND voided_at IS NOT NULL AND issued_at IS NULL
                        """, invoice));
                assertEquals(0, fixture.number("SELECT count(*) FROM invoice_lines WHERE invoice_id=?", invoice));
                assertEquals(0, fixture.number("SELECT count(*) FROM outbox_events WHERE aggregate_id=?", invoice));
                assertEquals(1, fixture.number("""
                        SELECT count(*) FROM audit_records WHERE resource_id=? AND outcome='SUCCESS'
                            AND action='FINALIZATION_INVOICE_VOIDED'
                        """, invoice));
            }
        }
    }

    @Test
    void verifiedEmptyInputAndLateCancelBeforeCreateLeaveNoInvoiceOrOutboxEvent() throws Exception {
        UUID term = UUID.randomUUID(), student = UUID.randomUUID(), fee = open(term);
        UUID run = freeze(term, fee, List.of());
        try (var worker = issue()) {
            var created = registration(term, student, 3);
            consume(event(CANCEL, cancel(created)));
            consume(event(CREATE, created));
            assertEquals("CANCELLED", fixture.scalar("SELECT status FROM enrollment_projection WHERE registration_id=?",
                    id(created, "registrationId")));
            assertEquals(0, fixture.number("SELECT count(*) FROM finalization_students WHERE run_id=?", run));
            assertNull(invoice(term, student));
            assertEquals(0, fixture.number("SELECT count(*) FROM outbox_events WHERE payload#>>'{data,termId}'=?",
                    term.toString()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"audit_records", "outbox_events"})
    void rollsBackInvoiceLinesOutcomeAndEventOnMandatoryWriteFailure(String table) throws Exception {
        UUID term = UUID.randomUUID(), student = UUID.randomUUID(), fee = open(term);
        consume(event(CREATE, registration(term, student, 3)));
        UUID invoice = invoice(term, student);
        var before = image(invoice);
        UUID run = freeze(term, fee, List.of(snapshotRow(registration(term, student, 4))));
        String recordId = table.equals("audit_records") ? "resource_id" : "aggregate_id";
        fixture.execute("CREATE SEQUENCE issuance_failed_write");
        fixture.execute("""
                CREATE FUNCTION reject_issuance_write() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.%s = '%s'::uuid THEN
                        PERFORM nextval('issuance_failed_write');
                        RAISE EXCEPTION 'forced issuance write failure' USING ERRCODE='23514';
                    END IF;
                    RETURN NEW;
                END $$;
                """.formatted(recordId, invoice));
        fixture.execute("GRANT USAGE ON SEQUENCE issuance_failed_write TO billing_runtime");
        fixture.execute("CREATE TRIGGER reject_issuance_write BEFORE INSERT ON " + table
                + " FOR EACH ROW EXECUTE FUNCTION reject_issuance_write()");
        try (var worker = issue()) {
            try {
                await("trigger injected a mandatory write failure",
                        () -> Boolean.TRUE.equals(fixture.scalar("SELECT is_called FROM issuance_failed_write")));
                assertEquals(before, image(invoice));
                assertEquals(1, fixture.number("""
                        SELECT count(*) FROM finalization_students WHERE run_id=? AND student_id=?
                            AND status='PENDING' AND invoice_id IS NULL
                        """, run, student));
                assertEquals(0, fixture.number("SELECT count(*) FROM outbox_events WHERE aggregate_id=?", invoice));
                assertEquals(0, fixture.number("SELECT count(*) FROM audit_records WHERE resource_id=? AND action=?", invoice, ISSUED));
                assertEquals(0, fixture.number("SELECT issued_invoice_count FROM billing_finalization_runs WHERE run_id=?", run));
            } finally {
                fixture.execute("DROP TRIGGER reject_issuance_write ON " + table);
                fixture.execute("DROP FUNCTION reject_issuance_write()");
                fixture.execute("DROP SEQUENCE issuance_failed_write");
            }
            awaitOutcome(run, student, "ISSUED");
            assertIssuedEvent(invoice);
        }
    }

    private static void assertIssuedEvent(UUID invoice) throws Exception {
        assertEquals(1, fixture.number("""
                SELECT count(*) FROM outbox_events o JOIN invoices i ON i.invoice_id=o.aggregate_id
                JOIN audit_records a ON a.resource_id=i.invoice_id AND a.correlation_id=o.correlation_id
                WHERE o.aggregate_id=? AND o.event_type='InvoiceIssued.v1' AND o.aggregate_type='Invoice'
                    AND o.routing_key='university.billing.invoice-issued.v1' AND o.aggregate_version=i.version
                    AND o.event_id=(o.payload->>'eventId')::uuid AND o.correlation_id=(o.payload->>'correlationId')::uuid
                    AND o.occurred_at=i.issued_at AND (o.payload->>'occurredAt')::timestamptz=i.issued_at
                    AND (o.payload#>>'{data,issuedAt}')::timestamptz=i.issued_at
                    AND (o.payload#>>'{data,dueAt}')::timestamptz=i.due_at
                    AND (o.payload#>>'{data,amountVnd}')::bigint=i.amount_vnd
                    AND (o.payload#>>'{data,totalCredits}')::integer=i.total_credits
                    AND (o.payload#>>'{data,studentId}')::uuid=i.student_id
                    AND (o.payload#>>'{data,termId}')::uuid=i.term_id
                    AND (o.payload#>>'{data,feePolicyId}')::uuid=i.fee_policy_id
                    AND (o.payload#>>'{data,closureId}')::uuid=i.closure_id
                    AND o.aggregate_id=(o.payload->>'aggregateId')::uuid
                    AND o.aggregate_id=(o.payload#>>'{data,invoiceId}')::uuid
                    AND a.action=? AND a.outcome='SUCCESS' AND a.actor_issuer='urn:sdu:billing'
                """, invoice, ISSUED));
        String body = (String) fixture.scalar("SELECT payload::text FROM outbox_events WHERE aggregate_id=?", invoice);
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(
                Files.readString(Path.of(System.getProperty("sdu.repository.root"),
                        "contracts/json-schema/invoice-issued-v1.json")), InputFormat.JSON);
        assertTrue(schema.validate(body, InputFormat.JSON).isEmpty());
        var hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(new JsonCanonicalizer(body).getEncodedUTF8()));
        assertEquals(hash, fixture.scalar("SELECT payload_hash FROM outbox_events WHERE aggregate_id=?", invoice));
    }

    private static S1Applications.Application issue() throws Exception {
        return fixture.apps.launch("billing", Map.of("SDU_BILLING_FINALIZATION_WORKER_ENABLED", "false",
                "SDU_BILLING_ISSUANCE_ENABLED", "true"));
    }

    private static UUID open(UUID term) throws Exception {
        UUID fee = fixture.policy(term, PRICE);
        consume(event(OPEN, lifecycle(term, fee, false, 3, PRICE)));
        return fee;
    }

    private static ObjectNode snapshotRow(ObjectNode registration) {
        var row = registration.deepCopy();
        row.remove(List.of("status", "enrollmentPairVersion", "registeredAt", "cancelledAt"));
        return row;
    }

    private static UUID freeze(UUID term, UUID fee, List<ObjectNode> rows) throws Exception {
        var ordered = rows.stream().sorted(Comparator.comparing(row -> row.required("registrationId").asString())).toList();
        var lifecycle = lifecycle(term, fee, true, 4, PRICE);
        lifecycle.remove(List.of("termVersion", "unitPriceVnd", "readyAt", "openedAt"));
        lifecycle.put("version", 4).put("registrationCount", ordered.size()).put("snapshotHash", BillingSnapshotIT.hash(ordered));
        var page = JSON.createObjectNode().put("termId", term.toString())
                .put("closureId", lifecycle.required("closureId").asString())
                .put("totalRegistrations", ordered.size()).putNull("nextCursor");
        page.putArray("items").addAll(ordered);
        INPUTS.put(term, new Input(lifecycle, page));
        UUID run = request(term);
        await("verified snapshot", () -> "VERIFIED".equals(fixture.scalar(
                "SELECT snapshot_status FROM billing_term_state WHERE term_id=?", term)));
        return run;
    }

    private static UUID request(UUID term) throws Exception {
        var response = expect(call(billing, "POST", "/api/v1/admin/terms/" + term + "/finalize-invoices",
                finance, "{}", null), 202);
        return UUID.fromString(response.required("runId").asString());
    }

    private static void consume(ObjectNode event) throws Exception {
        fixture.publish(event);
        fixture.awaitReceipt(event);
    }

    private static void awaitOutcome(UUID run, UUID student, String status) throws Exception {
        await("student outcome " + status, () -> status.equals(fixture.scalar(
                "SELECT status FROM finalization_students WHERE run_id=? AND student_id=?", run, student)));
    }

    private static UUID invoice(UUID term, UUID student) throws Exception {
        return (UUID) fixture.scalar("SELECT invoice_id FROM invoices WHERE term_id=? AND student_id=?", term, student);
    }

    private static Object image(UUID invoice) throws Exception {
        return fixture.scalar("""
                SELECT jsonb_build_object('invoice',to_jsonb(i),'lines',
                    (SELECT jsonb_agg(to_jsonb(l) ORDER BY registration_id) FROM invoice_lines l WHERE l.invoice_id=i.invoice_id)
                )::text FROM invoices i WHERE invoice_id=?
                """, invoice);
    }

    private record Input(ObjectNode lifecycle, ObjectNode page) {}
}
