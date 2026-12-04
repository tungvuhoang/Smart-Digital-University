package vn.sdu.infrastructure;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;
import static vn.sdu.infrastructure.BillingReadIT.*;

class BillingFinalizationRequestIT {
    private static final AtomicReference<ObjectNode> LIFECYCLE = new AtomicReference<>();
    private static final AtomicInteger SNAPSHOT_READS = new AtomicInteger();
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
        authority.createContext("/internal/v1/terms/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith("/registrations")) {
                    SNAPSHOT_READS.incrementAndGet();
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                ObjectNode lifecycle = LIFECYCLE.get();
                if (lifecycle == null) {
                    exchange.sendResponseHeaders(503, -1);
                } else if (!path.equals("/internal/v1/terms/" + lifecycle.required("termId").asString()
                        + "/registration-status")) {
                    exchange.sendResponseHeaders(404, -1);
                } else {
                    byte[] body = JSON.writeValueAsBytes(lifecycle);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            }
        });
        authority.start();
        billing = fixture.launch("http://127.0.0.1:" + authority.getAddress().getPort(),
                java.util.Map.of("SDU_BILLING_FINALIZATION_WORKER_ENABLED", "false")).origin();
        finance = fixture.apps.foundation().financeAdminToken();
    }

    @AfterAll
    static void stop() throws Exception {
        if (authority != null) authority.stop(0);
        if (fixture != null) fixture.close();
    }

    @Test
    void validatesAuthoritativeClosureConfigurationBeforeCreatingAnything() throws Exception {
        UUID term = UUID.randomUUID();
        UUID frozen = fixture.policy(term, 450000);
        ObjectNode open = lifecycleResponse(term, frozen, false);
        LIFECYCLE.set(open);
        assertError(post(term, finance, "{}"), 409, "TERM_NOT_CLOSED");
        assertError(post(term, null, "{}"), 401, "UNAUTHENTICATED");
        assertError(post(term, fixture.apps.foundation().studentToken(), "{}"), 403, "FORBIDDEN");
        assertError(post(term, finance, "{\"extra\":true}"), 400, "INVALID_REQUEST");
        assertError(get(billing, status(term), finance), 404, "RESOURCE_NOT_FOUND");
        assertError(post(UUID.randomUUID(), finance, "{}"), 404, "RESOURCE_NOT_FOUND");

        var closed = lifecycleResponse(term, frozen, true);
        LIFECYCLE.set(closed.deepCopy().put("feePolicyId", UUID.randomUUID().toString()));
        assertError(post(term, finance, "{}"), 422, "INVALID_BUSINESS_CONFIGURATION");
        LIFECYCLE.set(closed.deepCopy().put("paymentDueAt", OPEN_AT));
        assertError(post(term, finance, "{}"), 422, "INVALID_BUSINESS_CONFIGURATION");
        LIFECYCLE.set(null);
        assertError(post(term, finance, "{}"), 503, "DEPENDENCY_UNAVAILABLE");
        assertEquals(0, fixture.number("SELECT count(*) FROM billing_finalization_runs WHERE term_id=?", term));
    }

    @Test
    void acceptsConcurrentRequestsForOneRunAndReadsExactPersistedStatus() throws Exception {
        UUID term = UUID.randomUUID();
        var closed = lifecycleResponse(term, fixture.policy(term, 450000), true);
        LIFECYCLE.set(closed);
        var start = new CountDownLatch(1);
        JsonNode accepted;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = List.of(pool.submit(() -> {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return post(term, finance, "{}");
            }), pool.submit(() -> {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return post(term, finance, "{}");
            }));
            start.countDown();
            accepted = expect(requests.get(0).get(10, TimeUnit.SECONDS), 202);
            assertEquals(accepted, expect(requests.get(1).get(10, TimeUnit.SECONDS), 202));
        }
        assertEquals(Set.of("runId", "termId", "closureId", "status"), Set.copyOf(accepted.propertyNames()));
        UUID run = UUID.fromString(accepted.required("runId").asString());
        assertEquals(term.toString(), accepted.required("termId").asString());
        assertEquals(closed.required("closureId"), accepted.required("closureId"));
        assertEquals("PENDING", accepted.required("status").asString());
        assertEquals(accepted, expect(post(term, finance, "{}"), 202));
        var status = expect(get(billing, status(term), finance), 200);
        assertEquals(JSON.createObjectNode().put("runId", run.toString()).put("termId", term.toString())
                .put("status", "PENDING").put("expectedRegistrationCount", 0).put("loadedRegistrationCount", 0)
                .put("issuedInvoiceCount", 0).put("voidInvoiceCount", 0).putNull("lastErrorCode").putNull("completedAt"), status);
        assertEquals(1, fixture.number("SELECT count(*) FROM billing_finalization_runs WHERE term_id=?", term));
        assertEquals(1, fixture.number("SELECT count(*) FROM audit_records WHERE resource_id=? AND outcome='SUCCESS'", run));
        assertEquals(0, fixture.number("SELECT count(*) FROM invoices WHERE term_id=?", term));
        assertEquals(0, SNAPSHOT_READS.get());
        LIFECYCLE.set(closed.deepCopy().put("closureId", UUID.randomUUID().toString()));
        assertError(post(term, finance, "{}"), 409, "SNAPSHOT_CONFLICT");
        assertEquals(1, fixture.number("SELECT count(*) FROM billing_finalization_runs WHERE term_id=?", term));
    }

    @Test
    void rollsBackAdmissionWhenMandatoryAuditCannotBeWritten() throws Exception {
        UUID term = UUID.randomUUID();
        LIFECYCLE.set(lifecycleResponse(term, fixture.policy(term, 450000), true));
        fixture.execute("""
                ALTER TABLE audit_records ADD CONSTRAINT reject_new_success_audits CHECK (outcome <> 'SUCCESS') NOT VALID
                """);
        try {
            assertError(post(term, finance, "{}"), 500, "INTERNAL_ERROR");
            assertEquals(0, fixture.number("SELECT count(*) FROM billing_finalization_runs WHERE term_id=?", term));
            assertEquals(0, fixture.number("SELECT count(*) FROM billing_term_state WHERE term_id=?", term));
        } finally {
            fixture.execute("ALTER TABLE audit_records DROP CONSTRAINT reject_new_success_audits");
        }
        expect(post(term, finance, "{}"), 202);
    }

    private static ObjectNode lifecycleResponse(UUID term, UUID policy, boolean closed) {
        var response = lifecycle(term, policy, closed, closed ? 4 : 3, 450000);
        response.remove(List.of("termVersion", "unitPriceVnd", "readyAt", "openedAt"));
        return response.put("version", closed ? 4 : 3);
    }

    private static java.net.http.HttpResponse<String> post(UUID term, String token, String body) throws Exception {
        return call(billing, "POST", "/api/v1/admin/terms/" + term + "/finalize-invoices", token, body, null);
    }

    private static String status(UUID term) {
        return "/api/v1/admin/terms/" + term + "/finalization-status";
    }

    private static void assertError(java.net.http.HttpResponse<String> response, int status, String code) {
        assertEquals(code, expect(response, status).required("code").asString());
    }
}
