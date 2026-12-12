package vn.sdu.infrastructure;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.erdtman.jcs.JsonCanonicalizer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;
import static vn.sdu.infrastructure.BillingReadIT.call;
import static vn.sdu.infrastructure.BillingReadIT.expect;
import static vn.sdu.infrastructure.BillingReadIT.get;

class BillingSnapshotIT {
    private static final Map<UUID, PeerTerm> TERMS = new ConcurrentHashMap<>();
    private static final String VERIFIED = "SNAPSHOT_VERIFIED";
    private static final String FAILED = "FAILED_NONRETRYABLE";
    @TempDir static Path temp;
    private static BillingInboxFixture fixture;
    private static HttpServer peer;
    private static ExecutorService peerExecutor;
    private static S1Applications.Application billing;
    private static String finance;

    @BeforeAll
    static void start() throws Exception {
        fixture = new BillingInboxFixture(temp);
        fixture.start();
        finance = fixture.apps.foundation().financeAdminToken();
        peer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        peerExecutor = Executors.newVirtualThreadPerTaskExecutor();
        peer.setExecutor(peerExecutor);
        peer.createContext("/internal/v1/terms/", BillingSnapshotIT::serve);
        peer.start();
        billing = launchControlled();
    }

    @AfterAll
    static void stop() throws Exception {
        if (peer != null) peer.stop(0);
        if (peerExecutor != null) peerExecutor.close();
        if (fixture != null) fixture.close();
    }

    @Test
    void handlesAnEmptyClosureThroughTheRealEnrollmentEndpoint() throws Exception {
        billing.process().destroy();
        assertTrue(billing.process().waitFor(10, TimeUnit.SECONDS));
        UUID term = UUID.randomUUID();
        UUID fee = fixture.policy(term, 450000);
        seedReadyTerm(fixture.apps, term, fee);
        var enrollment = fixture.apps.launch("enrollment", Map.of());
        var realBilling = fixture.launch(enrollment.origin().toString(),
                Map.of("SDU_BILLING_INBOX_ENABLED", "false"));
        try {
            String read = fixture.apps.foundation().serviceToken("billing", "enrollment.term.read");
            String token = fixture.apps.foundation().serviceToken("billing", "enrollment.snapshot.read");
            String base = "/internal/v1/terms/" + term;
            await("real Enrollment close", () -> "CLOSED".equals(expect(get(enrollment.origin(),
                    base + "/registration-status", read), 200).required("status").asString()));
            var closed = expect(get(enrollment.origin(), base + "/registration-status", read), 200);
            assertEquals(hash(List.of()), closed.required("snapshotHash").asString());
            var result = expect(get(enrollment.origin(), "/internal/v1/terms/" + term + "/registrations?closureId="
                    + closed.required("closureId").asString() + "&size=100", token), 200);
            assertEquals(0, result.required("totalRegistrations").asInt());
            assertTrue(result.required("nextCursor").isNull());
            submit(realBilling.origin(), term);
            awaitStatus(term, VERIFIED);
            assertEquals(0, loaded(term));
            assertNoInvoice(term);
        } finally {
            realBilling.process().destroy();
            assertTrue(realBilling.process().waitFor(10, TimeUnit.SECONDS));
            billing = launchControlled();
        }
    }

    static void seedReadyTerm(S1Applications apps, UUID term, UUID fee) throws Exception {
        UUID section = UUID.randomUUID();
        UUID course = UUID.randomUUID();
        String openAt = "2026-12-01T00:00:00Z";
        String closeAt = "2026-12-02T00:00:00Z";
        var snapshot = JSON.createObjectNode().put("sectionId", section.toString()).put("termId", term.toString())
                .put("courseId", course.toString()).put("sectionCode", "A").put("courseCode", "DBI101")
                .put("courseName", "Database Systems").put("credits", 3).put("capacity", 100).put("snapshotVersion", 1);
        snapshot.putArray("scheduleSlots").addObject().put("dayOfWeek", 1).put("startTime", "08:00:00").put("endTime", "09:00:00");
        String sectionHash = digest(snapshot.toString());
        var manifest = JSON.createObjectNode().put("termId", term.toString()).put("manifestVersion", 1)
                .put("registrationOpenAt", openAt).put("registrationCloseAt", closeAt).put("paymentDueAt", DUE_AT);
        manifest.putArray("expectedSections").addObject().put("sectionId", section.toString())
                .put("snapshotVersion", 1).put("snapshotHash", sectionHash);
        try (var db = apps.connection("enrollment")) {
            db.setAutoCommit(false);
            execute(db, """
                    INSERT INTO enrollment_terms(term_id,lifecycle_status,lifecycle_version,manifest_version,manifest_hash,
                        registration_open_at,registration_close_at,payment_due_at,fee_policy_id,unit_price_vnd,
                        expected_section_count,ready_at)
                    VALUES (?,'READY',2,1,?,?::timestamptz,?::timestamptz,?::timestamptz,?,450000,1,?::timestamptz)
                    """, term, digest(manifest.toString()), openAt, closeAt, DUE_AT, fee, openAt);
            execute(db, "INSERT INTO term_manifest_sections VALUES (?,?,1,?)", term, section, sectionHash);
            execute(db, """
                    INSERT INTO catalog_projection(section_id,term_id,course_id,section_code,course_code,course_name,
                        credits,capacity,snapshot_version,snapshot_hash,published_at)
                    VALUES (?,?,?,'A','DBI101','Database Systems',3,100,1,?,?::timestamptz)
                    """, section, term, course, sectionHash, openAt);
            execute(db, "INSERT INTO catalog_schedule_projection VALUES (?,0,1,'08:00','09:00')", section);
            execute(db, "INSERT INTO seat_ledger(section_id,capacity) VALUES (?,100)", section);
            db.commit();
        }
    }

    private static void execute(java.sql.Connection db, String sql, Object... arguments) throws Exception {
        try (var statement = db.prepareStatement(sql)) {
            for (int i = 0; i < arguments.length; i++) statement.setObject(i + 1, arguments[i]);
            assertEquals(1, statement.executeUpdate());
        }
    }

    @Test
    void deduplicatesIdenticalRowsAndCountsEachRegistrationOnce() throws Exception {
        UUID term = UUID.randomUUID();
        var row = row(term, UUID.randomUUID(), 3);
        accept(term, List.of(row), p -> cursor -> Reply.ok(p.page(null, row, row.deepCopy())));
        awaitStatus(term, VERIFIED);
        assertEquals(1, loaded(term));
        assertEquals(1, snapshotRows(term));
        assertNoInvoice(term);
    }

    @Test
    void rejectsConflictingRowsAndInvalidClosureCountHashOrderAndCredits() throws Exception {
        UUID conflict = UUID.randomUUID();
        var row = row(conflict, UUID.randomUUID(), 3);
        failSnapshot(conflict, List.of(row),
                p -> Reply.ok(p.page(null, row, row.deepCopy().put("credits", 4))));
        UUID closure = UUID.randomUUID();
        failSnapshot(closure, List.of(),
                p -> Reply.ok(p.page(null).put("closureId", UUID.randomUUID().toString())));
        UUID count = UUID.randomUUID();
        failSnapshot(count, List.of(row(count, UUID.randomUUID(), 3)), p -> Reply.ok(p.page(null)));
        UUID hash = UUID.randomUUID();
        var original = row(hash, UUID.randomUUID(), 3);
        failSnapshot(hash, List.of(original), p -> Reply.ok(p.page(null, original.deepCopy().put("courseCode", "OTHER"))));
        UUID order = UUID.randomUUID();
        var ordered = sorted(row(order, UUID.randomUUID(), 3), row(order, UUID.randomUUID(), 3));
        failSnapshot(order, ordered, p -> Reply.ok(p.page(null, ordered.get(1), ordered.get(0))));
        UUID credits = UUID.randomUUID();
        UUID student = UUID.randomUUID();
        var invalid = sorted(row(credits, student, 6), row(credits, student, 6), row(credits, student, 6),
                row(credits, student, 6), row(credits, student, 6));
        failSnapshot(credits, invalid, p -> Reply.ok(p.page(null, invalid.toArray(ObjectNode[]::new))));
        UUID cursor = UUID.randomUUID();
        var rows = sorted(row(cursor, UUID.randomUUID(), 2), row(cursor, UUID.randomUUID(), 3));
        accept(cursor, rows, p -> next -> next == null
                ? Reply.ok(p.page("foreign-cursor", rows.getFirst()))
                : new Reply(400, JSON.createObjectNode().put("code", "INVALID_CURSOR")));
        awaitStatus(cursor, FAILED);
        assertEquals("INVALID_CURSOR", fixture.scalar("""
                SELECT last_error_code FROM billing_finalization_runs WHERE term_id=?
                """, cursor));
        assertEquals(1, loaded(cursor));
        assertNoInvoice(cursor);
    }

    @Test
    void continuesFromCommittedCursorAfterDependencyFailureAndProcessCrash() throws Exception {
        UUID term = UUID.randomUUID();
        var rows = sorted(row(term, UUID.randomUUID(), 2), row(term, UUID.randomUUID(), 3));
        var stopped = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = new AtomicInteger();
        var next = new AtomicInteger();
        accept(term, rows, p -> cursor -> {
            if (cursor == null) {
                first.incrementAndGet();
                return Reply.ok(p.page("page-2", rows.getFirst()));
            }
            assertEquals("page-2", cursor);
            return switch (next.incrementAndGet()) {
                case 1 -> new Reply(503, null);
                case 2 -> {
                    stopped.countDown();
                    try {
                        assertTrue(release.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(interrupted);
                    }
                    yield Reply.ok(p.page(null, rows.getLast()));
                }
                default -> Reply.ok(p.page(null, rows.getLast()));
            };
        });
        try {
            assertTrue(stopped.await(22, TimeUnit.SECONDS), "worker did not retry the saved cursor");
            assertEquals(1, loaded(term));
            assertEquals(1, snapshotRows(term));
            assertEquals("page-2", fixture.scalar("""
                    SELECT snapshot_cursor FROM billing_finalization_runs WHERE term_id=? FOR UPDATE NOWAIT
                    """, term));
            assertEquals("LOADING_SNAPSHOT", fixture.scalar("""
                    SELECT status FROM billing_finalization_runs WHERE term_id=?
                    """, term));
            assertNoInvoice(term);
            billing.process().destroyForcibly();
            assertTrue(billing.process().waitFor(10, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
        billing = launchControlled();
        awaitStatus(term, VERIFIED);
        assertEquals(1, first.get(), "recovery fetched the first page again");
        assertTrue(next.get() >= 3);
        assertEquals(2, loaded(term));
        assertEquals(2, snapshotRows(term));
        assertNoInvoice(term);
    }

    @Test
    void ignoresAnInFlightResponseAfterAnotherClaimHasReplacedIt() throws Exception {
        UUID term = UUID.randomUUID();
        var row = row(term, UUID.randomUUID(), 3);
        var inflight = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = new AtomicBoolean(true);
        accept(term, List.of(row), p -> cursor -> {
            if (!first.getAndSet(false)) return Reply.ok(p.page(null, row));
            inflight.countDown();
            try {
                assertTrue(release.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
            return Reply.ok(p.page(null, row.deepCopy().put("credits", 4)));
        });
        try {
            assertTrue(inflight.await(10, TimeUnit.SECONDS));
            fixture.execute("""
                    UPDATE billing_finalization_runs SET claim_token=?,lease_until=clock_timestamp()+interval '30 seconds'
                    WHERE term_id=?
                    """, UUID.randomUUID(), term);
        } finally {
            release.countDown();
        }
        fixture.execute("UPDATE billing_finalization_runs SET lease_until=clock_timestamp() WHERE term_id=?", term);
        awaitStatus(term, VERIFIED);
        assertEquals(3, fixture.number("SELECT credits FROM final_registration_snapshot WHERE term_id=?", term));
    }

    private static S1Applications.Application launchControlled() throws Exception {
        return fixture.launch("http://127.0.0.1:" + peer.getAddress().getPort());
    }

    private static void failSnapshot(UUID term, List<ObjectNode> expected, Function<PeerTerm, Reply> fault)
            throws Exception {
        accept(term, expected, p -> cursor -> fault.apply(p));
        awaitStatus(term, FAILED);
        assertEquals("SNAPSHOT_CONFLICT", fixture.scalar("SELECT last_error_code FROM billing_finalization_runs WHERE term_id=?", term));
        assertEquals(0, snapshotRows(term));
        assertEquals(0, loaded(term));
        assertNoInvoice(term);
    }

    private static void accept(UUID term, List<ObjectNode> rows, Function<PeerTerm, Function<String, Reply>> pages)
            throws Exception {
        var lifecycle = lifecycle(term, fixture.policy(term, 450000), true, 4, 450000);
        lifecycle.remove(List.of("termVersion", "unitPriceVnd", "readyAt", "openedAt"));
        lifecycle.put("version", 4).put("registrationCount", rows.size()).put("snapshotHash", hash(rows));
        TERMS.put(term, new PeerTerm(lifecycle, pages));
        submit(billing.origin(), term);
    }

    static void submit(URI billing, UUID term) throws Exception {
        expect(call(billing, "POST", "/api/v1/admin/terms/" + term + "/finalize-invoices", finance, "{}", null), 202);
    }

    private static void awaitStatus(UUID term, String status) throws Exception {
        await(status + " on " + term, () -> status.equals(fixture.scalar(
                "SELECT status FROM billing_finalization_runs WHERE term_id=?", term)));
    }

    private static long snapshotRows(UUID term) throws Exception {
        return fixture.number("SELECT count(*) FROM final_registration_snapshot WHERE term_id=?", term);
    }

    private static long loaded(UUID term) throws Exception {
        return fixture.number("SELECT loaded_registration_count FROM billing_finalization_runs WHERE term_id=?", term);
    }

    private static void assertNoInvoice(UUID term) throws Exception {
        assertEquals(0, fixture.number("SELECT count(*) FROM invoices WHERE term_id=?", term));
    }

    static ObjectNode row(UUID term, UUID student, int credits) {
        var row = registration(term, student, credits);
        row.remove(List.of("status", "enrollmentPairVersion", "registeredAt", "cancelledAt"));
        return row;
    }

    private static List<ObjectNode> sorted(ObjectNode... rows) {
        return java.util.Arrays.stream(rows)
                .sorted(java.util.Comparator.comparing(row -> row.required("registrationId").asString())).toList();
    }

    static String hash(List<ObjectNode> rows) throws Exception {
        return digest(JSON.createArrayNode().addAll(rows).toString());
    }

    private static String digest(String value) throws Exception {
        byte[] bytes = new JsonCanonicalizer(value).getEncodedUTF8();
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void serve(HttpExchange request) throws IOException {
        try (request) {
            var path = request.getRequestURI().getPath().split("/");
            var term = TERMS.get(UUID.fromString(path[4]));
            if (term == null) {
                request.sendResponseHeaders(404, -1);
                return;
            }
            assertNotNull(request.getRequestHeaders().getFirst("Authorization"));
            var query = request.getRequestURI().getQuery();
            var parameters = query == null ? List.<String>of() : List.of(query.split("&"));
            var reply = path[5].equals("registration-status") ? Reply.ok(term.lifecycle())
                    : term.pages().apply(term).apply(parameters.stream().filter(value -> value.startsWith("cursor="))
                            .findFirst().map(value -> value.substring("cursor=".length())).orElse(null));
            if (reply.body() == null) {
                request.sendResponseHeaders(reply.status(), -1);
            } else {
                byte[] body = JSON.writeValueAsBytes(reply.body());
                request.getResponseHeaders().set("Content-Type", "application/json");
                request.sendResponseHeaders(reply.status(), body.length);
                request.getResponseBody().write(body);
            }
        }
    }

    private record PeerTerm(ObjectNode lifecycle, Function<PeerTerm, Function<String, Reply>> pages) {
        ObjectNode page(String cursor, ObjectNode... rows) {
            var page = JSON.createObjectNode().put("termId", lifecycle.required("termId").asString())
                    .put("closureId", lifecycle.required("closureId").asString())
                    .put("totalRegistrations", lifecycle.required("registrationCount").asInt())
                    .put("nextCursor", cursor);
            page.putArray("items").addAll(List.of(rows));
            return page;
        }
    }

    private record Reply(int status, ObjectNode body) {
        static Reply ok(ObjectNode body) {
            return new Reply(200, body);
        }
    }
}
