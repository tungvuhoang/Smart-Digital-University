package vn.sdu.infrastructure;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;
import static vn.sdu.infrastructure.BillingReadIT.call;
import static vn.sdu.infrastructure.BillingReadIT.expect;

class BillingInputFreezeIT {
    private static final Map<UUID, VerifiedInput> INPUTS = new ConcurrentHashMap<>();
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
        authority.createContext("/internal/v1/terms/", BillingInputFreezeIT::serve);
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
    void freezesUnionAndSupersedesPendingBeforeAConcurrentLateEventCanTouchTheDraft() throws Exception {
        UUID term = UUID.randomUUID();
        UUID fee = fixture.policy(term, 450000);
        UUID pending = UUID.randomUUID();
        UUID draftOnly = UUID.randomUUID();
        UUID snapshotOnly = UUID.randomUUID();
        consume(event(OPEN, lifecycle(term, fee, false, 3, 450000)));
        var retained = registration(term, pending, 6);
        consume(event(CREATE, retained));
        for (int i = 0; i < 3; i++) consume(event(CREATE, registration(term, pending, 6)));
        var draft = invoiceImage(term);
        consume(event(CREATE, registration(term, pending, 6)));
        assertEquals(draft, invoiceImage(term));
        var pendingSince = fixture.scalar("""
                SELECT pending_since FROM draft_reconciliation_pending WHERE term_id=? AND student_id=?
                """, term, pending);
        assertNotNull(pendingSince);
        consume(event(CREATE, registration(term, draftOnly, 3)));
        var beforeFreeze = invoiceImage(term);
        assertEquals(24, fixture.number("SELECT total_credits FROM invoices WHERE term_id=? AND student_id=?", term, pending));

        var retainedRow = retained.deepCopy();
        retainedRow.remove(List.of("status", "enrollmentPairVersion", "registeredAt", "cancelledAt"));
        var input = input(term, fee, List.of(retainedRow, BillingSnapshotIT.row(term, snapshotOnly, 3)), true);
        UUID run = request(term);
        var raced = event(CREATE, registration(term, pending, 6));
        try {
            assertTrue(input.checkpoint().await(12, TimeUnit.SECONDS), "worker did not reach Enrollment page read");
            try (var holder = fixture.apps.connection("billing")) {
                holder.setAutoCommit(false);
                lockTerm(holder, term);
                assertEquals(beforeFreeze, invoiceImage(term));
                input.release().countDown();
                waitForLock(holder, """
                        SELECT EXISTS (SELECT 1 FROM pg_locks WHERE NOT granted
                            AND pg_backend_pid()=ANY(pg_blocking_pids(pid)))
                        """, null);
                fixture.publish(raced);
                waitForLock(holder, """
                        SELECT EXISTS (SELECT 1 FROM pg_locks WHERE NOT granted AND locktype='advisory'
                            AND ((classid::bigint << 32) | objid::bigint)=hashtextextended('sdu:billing:term:'||?::text,0))
                        """, term);
                holder.commit();
            }
        } finally {
            input.release().countDown();
        }
        awaitVerified(term);
        fixture.awaitReceipt(raced);
        assertEquals(beforeFreeze, invoiceImage(term));
        for (UUID student : List.of(pending, draftOnly, snapshotOnly)) {
            assertEquals(1, fixture.number("""
                    SELECT count(*) FROM finalization_students WHERE run_id=? AND student_id=?
                        AND status='PENDING' AND invoice_id IS NULL
                    """, run, student));
        }
        assertEquals(3, fixture.number("SELECT count(*) FROM finalization_students WHERE run_id=?", run));
        assertEquals(0, fixture.number("SELECT count(*) FROM draft_reconciliation_pending WHERE term_id=?", term));
        assertEquals(1, fixture.number("""
                SELECT count(*) FROM audit_records WHERE action='FINALIZATION_SNAPSHOT_VERIFIED' AND resource_id=?
                """, run));
        assertEquals(pendingSince, fixture.scalar("""
                SELECT (metadata->>'pendingSince')::timestamptz FROM audit_records
                WHERE action='DRAFT_RECONCILIATION_SUPERSEDED' AND resource_id=? AND metadata->>'studentId'=?
                """, run, pending.toString()));

        var lateCancel = event(CANCEL, cancel(retained));
        consume(lateCancel);
        fixture.publish(raced);
        fixture.publish(lateCancel);
        assertEquals(run, request(term));
        await("late events and redeliveries acknowledged", () -> fixture.rabbit.depth(QUEUE) == 0);
        assertEquals("CANCELLED", fixture.scalar("SELECT status FROM enrollment_projection WHERE registration_id=?",
                id(retained, "registrationId")));
        assertEquals("ACTIVE", fixture.scalar("SELECT status FROM enrollment_projection WHERE registration_id=?",
                id(raced, "aggregateId")));
        for (ObjectNode late : List.of(raced, lateCancel)) {
            assertEquals(1, fixture.number("""
                    SELECT count(*) FROM audit_records WHERE action='FINALIZATION_SNAPSHOT_DISCREPANCY'
                        AND resource_id=? AND correlation_id=? AND metadata->>'eventId'=?
                    """, id(late, "aggregateId"), id(late, "correlationId"), id(late, "eventId").toString()));
        }
        assertEquals(beforeFreeze, invoiceImage(term));
        assertEquals(0, fixture.number("SELECT count(*) FROM draft_reconciliation_pending WHERE term_id=?", term));
        assertEquals(3, fixture.number("SELECT count(*) FROM finalization_students WHERE run_id=?", run));
    }

    @Test
    void rollsBackVerifiedSnapshotAndWorkSetTogetherOnAFailedFreezeWrite() throws Exception {
        UUID term = UUID.randomUUID();
        UUID student = UUID.randomUUID();
        input(term, fixture.policy(term, 450000), List.of(BillingSnapshotIT.row(term, student, 3)), false);
        fixture.execute("ALTER TABLE finalization_students ADD CONSTRAINT reject_freeze_student CHECK (student_id <> '"
                + student + "'::uuid) NOT VALID");
        UUID run;
        try {
            run = request(term);
            await("retryable freeze failure", () -> "FAILED_RETRYABLE".equals(fixture.scalar(
                    "SELECT status FROM billing_finalization_runs WHERE run_id=?", run)));
            assertEquals("LOADING", fixture.scalar("SELECT snapshot_status FROM billing_term_state WHERE term_id=?", term));
            assertEquals(0, fixture.number("SELECT count(*) FROM final_registration_snapshot WHERE term_id=?", term));
            assertEquals(0, fixture.number("SELECT count(*) FROM finalization_students WHERE run_id=?", run));
        } finally {
            fixture.execute("ALTER TABLE finalization_students DROP CONSTRAINT reject_freeze_student");
        }
        awaitVerified(term);
        assertEquals(1, fixture.number("SELECT count(*) FROM final_registration_snapshot WHERE term_id=?", term));
        assertEquals(1, fixture.number("SELECT count(*) FROM finalization_students WHERE run_id=?", run));
    }

    private static void lockTerm(Connection holder, UUID term) throws Exception {
        try (var lock = holder.prepareStatement("SELECT term_id FROM billing_term_state WHERE term_id=? FOR UPDATE")) {
            lock.setObject(1, term);
            try (var rows = lock.executeQuery()) {
                assertTrue(rows.next());
            }
        }
    }

    private static void waitForLock(Connection holder, String sql, UUID term) throws Exception {
        long deadline = System.nanoTime() + Duration.ofMillis(800).toNanos();
        try (var check = holder.prepareStatement(sql)) {
            if (term != null) check.setObject(1, term);
            do {
                try (var rows = check.executeQuery()) {
                    assertTrue(rows.next());
                    if (rows.getBoolean(1)) return;
                }
                Thread.sleep(10);
            } while (System.nanoTime() < deadline);
        }
        fail("Expected concurrent Billing work to wait on the term");
    }

    private static Object invoiceImage(UUID term) throws Exception {
        return fixture.scalar("""
                SELECT jsonb_agg(jsonb_build_object('invoice',to_jsonb(i),'lines',
                    (SELECT jsonb_agg(to_jsonb(l) ORDER BY l.registration_id) FROM invoice_lines l WHERE l.invoice_id=i.invoice_id))
                    ORDER BY i.invoice_id)::text FROM invoices i WHERE i.term_id=?
                """, term);
    }

    private static void consume(ObjectNode event) throws Exception {
        fixture.publish(event);
        fixture.awaitReceipt(event);
    }

    private static UUID request(UUID term) throws Exception {
        return UUID.fromString(expect(call(billing, "POST", "/api/v1/admin/terms/" + term + "/finalize-invoices",
                finance, "{}", null), 202).required("runId").asString());
    }

    private static void awaitVerified(UUID term) throws Exception {
        await("verified input barrier", () -> "VERIFIED".equals(fixture.scalar(
                "SELECT snapshot_status FROM billing_term_state WHERE term_id=?", term)));
    }

    private static VerifiedInput input(UUID term, UUID policy, List<ObjectNode> rows, boolean gated) throws Exception {
        var ordered = rows.stream().sorted(Comparator.comparing(row -> row.required("registrationId").asString())).toList();
        var lifecycle = lifecycle(term, policy, true, 4, 450000);
        lifecycle.remove(List.of("termVersion", "unitPriceVnd", "readyAt", "openedAt"));
        lifecycle.put("version", 4).put("registrationCount", ordered.size()).put("snapshotHash", BillingSnapshotIT.hash(ordered));
        var page = JSON.createObjectNode().put("termId", term.toString())
                .put("closureId", lifecycle.required("closureId").asString())
                .put("totalRegistrations", ordered.size()).putNull("nextCursor");
        page.putArray("items").addAll(ordered);
        var input = new VerifiedInput(lifecycle, page, new CountDownLatch(1), new CountDownLatch(gated ? 1 : 0));
        INPUTS.put(term, input);
        return input;
    }

    private static void serve(HttpExchange request) throws IOException {
        try (request) {
            var path = request.getRequestURI().getPath().split("/");
            var input = INPUTS.get(UUID.fromString(path[4]));
            if (input == null) {
                request.sendResponseHeaders(404, -1);
                return;
            }
            ObjectNode body;
            if (path[5].equals("registration-status")) {
                body = input.lifecycle();
            } else {
                input.checkpoint().countDown();
                try {
                    assertTrue(input.release().await(12, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
                body = input.page();
            }
            byte[] bytes = JSON.writeValueAsBytes(body);
            request.getResponseHeaders().set("Content-Type", "application/json");
            request.sendResponseHeaders(200, bytes.length);
            request.getResponseBody().write(bytes);
        }
    }

    private record VerifiedInput(ObjectNode lifecycle, ObjectNode page, CountDownLatch checkpoint,
                                 CountDownLatch release) {}
}
