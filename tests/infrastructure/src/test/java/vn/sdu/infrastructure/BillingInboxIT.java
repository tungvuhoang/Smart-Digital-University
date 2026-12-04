package vn.sdu.infrastructure;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;

class BillingInboxIT {
    @TempDir static Path temp;
    private static BillingInboxFixture fixture;
    private static HttpServer authority;
    private static S1Applications.Application billing;
    private static String authorityUrl;
    private static final AtomicReference<ObjectNode> termResponse = new AtomicReference<>();
    private static final AtomicInteger authorityCalls = new AtomicInteger();

    @BeforeAll
    static void start() throws Exception {
        fixture = new BillingInboxFixture(temp);
        fixture.start();
        authority = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        authority.createContext("/internal/v1/terms/", request -> {
            try (request) {
                var body = termResponse.get();
                authorityCalls.incrementAndGet();
                if (body == null) {
                    request.sendResponseHeaders(503, -1);
                } else if (!request.getRequestURI().getPath().equals("/internal/v1/terms/" + body.required("termId").asString()
                        + "/registration-status") || request.getRequestHeaders().getFirst("Authorization") == null) {
                    request.sendResponseHeaders(403, -1);
                } else {
                    byte[] bytes = JSON.writeValueAsBytes(body);
                    request.getResponseHeaders().set("Content-Type", "application/json");
                    request.getResponseHeaders().set("X-Expected-Sections", "1");
                    request.getResponseHeaders().set("X-Received-Sections", "1");
                    request.getResponseHeaders().set("X-Lifecycle-Updated-At", OPEN_AT);
                    request.sendResponseHeaders(200, bytes.length);
                    request.getResponseBody().write(bytes);
                }
            }
        });
        authority.start();
        authorityUrl = "http://127.0.0.1:" + authority.getAddress().getPort();
        billing = fixture.launch(authorityUrl);
    }

    @AfterAll
    static void stop() throws Exception {
        try {
            if (fixture != null) fixture.close();
        } finally {
            if (authority != null) authority.stop(0);
        }
    }

    @Test
    void cancelBeforeCreateAndHistoricalConflictLeaveTombstone() throws Exception {
        UUID term = UUID.randomUUID();
        UUID policy = fixture.policy(term, 450000);
        var close = event(CLOSED, lifecycle(term, policy, true, 4, 450000));
        fixture.publish(close);
        fixture.awaitReceipt(close);
        var open = event(OPEN, lifecycle(term, policy, false, 3, 450000));
        fixture.publish(open);
        fixture.awaitReceipt(open);
        assertEquals("IGNORED_STALE", outcome(open));
        assertEquals("CLOSED", fixture.scalar("SELECT registration_status FROM billing_term_state WHERE term_id=?", term));

        var data = registration(term, UUID.randomUUID(), 3);
        UUID registration = id(data, "registrationId");
        var cancelled = event(CANCEL, cancel(data));
        fixture.publish(cancelled);
        fixture.awaitReceipt(cancelled);
        var created = event(CREATE, data);
        fixture.publish(created);
        fixture.awaitReceipt(created);
        assertEquals("IGNORED_STALE", outcome(created));
        assertEquals("CANCELLED", fixture.scalar("SELECT status FROM enrollment_projection WHERE registration_id=?", registration));

        fixture.publish(created.deepCopy());
        var repeat = event(CANCEL, cancel(data));
        fixture.publish(repeat);
        fixture.awaitReceipt(repeat);
        assertEquals("IGNORED_EQUAL", outcome(repeat));
        var historyConflict = event(CREATE, data.deepCopy().put("courseCode", "DIFFERENT"));
        fixture.publish(historyConflict);
        awaitDead(historyConflict, "AGGREGATE_VERSION_CONFLICT");

        var envelopeConflict = created.deepCopy().put("correlationId", UUID.randomUUID().toString());
        fixture.publish(envelopeConflict);
        awaitDead(envelopeConflict, "EVENT_ID_CONFLICT");
        assertEquals(1, fixture.number("SELECT count(*) FROM inbox_events WHERE event_id=?", id(created, "eventId")));
        assertEquals(2, fixture.number("SELECT aggregate_version FROM enrollment_projection WHERE registration_id=?", registration));
    }

    @Test
    void earlyDeliveryWaitsForAuthorityAndComparesSubsequentOpen() throws Exception {
        UUID term = UUID.randomUUID();
        UUID policy = fixture.policy(term, 450000);
        var data = lifecycle(term, policy, false, 3, 450000);
        var early = event(CREATE, registration(term, UUID.randomUUID(), 3));
        var response = data.deepCopy().put("version", 3);
        response.remove(java.util.List.of("termVersion", "unitPriceVnd", "readyAt", "openedAt"));
        int before = authorityCalls.get();
        fixture.publish(early);
        try {
            await("failed authority lookup", () -> authorityCalls.get() > before);
            assertNull(outcome(early));
            assertEquals(0, fixture.number("SELECT count(*) FROM enrollment_projection WHERE term_id=?", term));
            await("broker observes the unacknowledged early delivery",
                    () -> fixture.rabbit.ready(QUEUE) == 0 && fixture.rabbit.depth(QUEUE) > 0);
        } finally {
            termResponse.set(response);
        }
        fixture.awaitReceipt(early);
        var open = event(OPEN, data);
        fixture.publish(open);
        fixture.awaitReceipt(open);
        assertEquals("IGNORED_EQUAL", outcome(open));
        assertEquals(1, fixture.number("SELECT count(*) FROM enrollment_projection WHERE term_id=? AND status='ACTIVE'", term));
        await("early delivery and lifecycle event are acknowledged", () -> fixture.rabbit.depth(QUEUE) == 0);
    }

    @Test
    void uncommittedProjectionFailureLeavesDeliveryUnacknowledgedAndRedelivers() throws Exception {
        UUID term = UUID.randomUUID();
        UUID policy = fixture.policy(term, 450000);
        var open = event(OPEN, lifecycle(term, policy, false, 3, 450000));
        fixture.publish(open);
        fixture.awaitReceipt(open);
        var create = event(CREATE, registration(term, UUID.randomUUID(), 4).put("courseCode", "FAIL_DB"));
        fixture.execute("ALTER TABLE enrollment_projection ADD CONSTRAINT billing_test_fail CHECK (course_code <> 'FAIL_DB')");
        try {
            fixture.publish(create);
            await("in-flight delivery", () -> fixture.rabbit.ready(QUEUE) == 0 && fixture.rabbit.depth(QUEUE) > 0);
            assertNull(outcome(create));
            assertEquals(0, fixture.number("SELECT count(*) FROM enrollment_projection WHERE term_id=?", term));
            billing.process().destroyForcibly();
            assertTrue(billing.process().waitFor(10, TimeUnit.SECONDS));
            await("broker requeues on disconnect", () -> fixture.rabbit.ready(QUEUE) > 0);
        } finally {
            fixture.execute("ALTER TABLE enrollment_projection DROP CONSTRAINT billing_test_fail");
        }
        billing = fixture.launch(authorityUrl);
        fixture.awaitReceipt(create);
        await("post-commit ACK", () -> fixture.rabbit.depth(QUEUE) == 0);
        assertEquals(1, fixture.number("SELECT count(*) FROM enrollment_projection WHERE term_id=?", term));
    }

    @Test
    void databaseAccessFailureKeepsMessageUntilRuntimeCanCommit() throws Exception {
        UUID term = UUID.randomUUID();
        UUID policy = fixture.policy(term, 450000);
        var open = event(OPEN, lifecycle(term, policy, false, 3, 450000));
        fixture.execute("REVOKE SELECT ON inbox_events FROM billing_runtime");
        try {
            fixture.publish(open);
            await("unacknowledged delivery while DB access is unavailable",
                    () -> fixture.rabbit.ready(QUEUE) == 0 && fixture.rabbit.depth(QUEUE) > 0);
            assertNull(outcome(open));
            assertEquals(0, fixture.number("SELECT count(*) FROM billing_term_state WHERE term_id=?", term));
        } finally {
            fixture.execute("GRANT SELECT ON inbox_events TO billing_runtime");
        }
        fixture.awaitReceipt(open);
        await("ACK after restored DB access", () -> fixture.rabbit.depth(QUEUE) == 0);
    }

    @Test
    void concurrentSameAggregateSerializesAndSchemaPoisonQuarantines() throws Exception {
        UUID term = UUID.randomUUID();
        UUID policy = fixture.policy(term, 450000);
        var open = event(OPEN, lifecycle(term, policy, false, 3, 450000));
        fixture.publish(open);
        fixture.awaitReceipt(open);
        var registration = registration(term, UUID.randomUUID(), 3);
        var create = event(CREATE, registration);
        var equal = event(CREATE, registration);
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var one = executor.submit(() -> { fixture.publish(create); return null; });
            var two = executor.submit(() -> { fixture.publish(equal); return null; });
            one.get(15, TimeUnit.SECONDS);
            two.get(15, TimeUnit.SECONDS);
        }
        fixture.awaitReceipt(create);
        fixture.awaitReceipt(equal);
        assertEquals(java.util.Set.of("APPLIED", "IGNORED_EQUAL"), java.util.Set.of(outcome(create), outcome(equal)));
        assertEquals(1, fixture.number("SELECT count(*) FROM enrollment_projection WHERE term_id=?", term));

        var poison = event(CREATE, registration(term, UUID.randomUUID(), 7));
        fixture.publish(poison);
        awaitDead(poison, "INVALID_EVENT_SCHEMA");
        assertNull(outcome(poison));
        assertEquals(1, fixture.number("SELECT count(*) FROM enrollment_projection WHERE term_id=?", term));
    }

    private static Object outcome(ObjectNode event) throws Exception {
        return fixture.scalar("SELECT outcome FROM inbox_events WHERE event_id=?", id(event, "eventId"));
    }

    private static void awaitDead(ObjectNode event, String code) throws Exception {
        await("quarantine " + code, () -> fixture.number("SELECT count(*) FROM dead_messages WHERE event_id=? AND error_code=?",
                id(event, "eventId"), code) == 1);
    }
}
