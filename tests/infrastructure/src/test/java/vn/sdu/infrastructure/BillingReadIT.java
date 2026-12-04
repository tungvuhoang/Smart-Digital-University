package vn.sdu.infrastructure;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;

class BillingReadIT {
    static final String ME = "/api/v1/invoices/me";
    static final String ADMIN = "/api/v1/admin/invoices";
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    @TempDir static Path temp;
    private static BillingInboxFixture fixture;
    private static S1Applications.Application student;
    private static S1Applications.Application billing;

    @BeforeAll
    static void start() throws Exception {
        fixture = new BillingInboxFixture(temp);
        var realm = JSON.readTree(Path.of(System.getProperty("sdu.repository.root"), "infra/keycloak/sdu-realm.json").toFile());
        var users = (ArrayNode) realm.required("users");
        var unmapped = (ObjectNode) users.valueStream().filter(user -> "sdu-test-student".equals(user.path("username").asString()))
                .findFirst().orElseThrow().deepCopy();
        unmapped.put("username", "sdu-unmapped-student").put("email", "sdu-unmapped-student@sdu.example")
                .put("id", UUID.randomUUID().toString());
        users.add(unmapped);
        var realmPath = temp.resolve("billing-read-realm.json");
        JSON.writeValue(realmPath.toFile(), realm);
        fixture.start(realmPath);
        student = fixture.apps.launch("student", Map.of());
        billing = launch(student.origin().toString());
    }

    @AfterAll
    static void stop() throws Exception {
        if (fixture != null) fixture.close();
    }

    @Test
    void authoritativeIdentityAbsenceIsDistinctFromAnEmptyInvoicePage() throws Exception {
        String mapped = fixture.apps.foundation().studentToken("sdu-test-student-002");
        String unmapped = fixture.apps.foundation().studentToken("sdu-unmapped-student");
        var own = get(billing.origin(), ME, mapped);
        assertEquals(JSON.readTree("""
                {"items":[],"page":0,"size":20,"totalElements":0,"totalPages":0}
                """), expect(own, 200));
        assertError(get(billing.origin(), ME, unmapped), 404, "RESOURCE_NOT_FOUND");
        assertError(get(billing.origin(), ME, null), 401, "UNAUTHENTICATED");
        assertError(get(billing.origin(), ME, "invalid"), 401, "INVALID_TOKEN");
        assertError(get(billing.origin(), ME, fixture.apps.foundation().financeAdminToken()), 403, "FORBIDDEN");
        String wrongAudience = fixture.apps.foundation().serviceToken("enrollment", "student.identity.read");
        assertError(get(billing.origin(), ME, wrongAudience), 401, "INVALID_TOKEN");
        assertError(get(billing.origin(), ADMIN + "?termId=" + UUID.randomUUID(), mapped), 403, "FORBIDDEN");
    }

    @Test
    void studentAndFinanceFilterAndPageExactDraftsWithoutLeakingOtherOwners() throws Exception {
        String token = fixture.apps.foundation().studentToken();
        String otherToken = fixture.apps.foundation().studentToken("sdu-test-student-003");
        String finance = fixture.apps.foundation().financeAdminToken();
        UUID owner = studentId(token);
        UUID other = studentId(otherToken);
        UUID term = term();
        UUID secondTerm = term();
        var data = registration(term, owner, 3);
        consume(event(CREATE, data));
        consume(event(CREATE, registration(term, other, 4)));
        consume(event(CREATE, registration(secondTerm, owner, 2)));

        var request = HttpRequest.newBuilder(billing.origin().resolve(ME + "?termId=" + term + "&status=DRAFT"))
                .header("Authorization", "Bearer " + token).header("X-Student-Id", other.toString()).GET().build();
        var page = expect(HTTP.send(request, HttpResponse.BodyHandlers.ofString()), 200);
        assertEquals(1, page.required("totalElements").asInt());
        var item = page.required("items").required(0);
        assertEquals(owner.toString(), item.required("studentId").asString());
        assertEquals(term.toString(), item.required("termId").asString());
        assertEquals("DRAFT", item.required("status").asString());
        assertEquals("VND", item.required("currency").asString());
        assertEquals(DUE_AT, item.required("dueAt").asString());
        assertTrue(item.required("issuedAt").isNull());
        assertTrue(item.required("paidAt").isNull());
        assertEquals(3, item.required("totalCredits").asInt());
        assertEquals(1350000, item.required("amountVnd").asLong());
        var line = item.required("lines").required(0);
        for (var key : Set.of("registrationId", "courseId", "courseCode", "sectionId", "credits")) {
            assertEquals(data.required(key), line.required(key));
        }
        assertEquals(450000, line.required("unitPriceVnd").asLong());
        assertEquals(1350000, line.required("lineAmountVnd").asLong());
        assertEquals(2, expect(get(billing.origin(), ME + "?size=1", token), 200).required("totalPages").asInt());
        assertEquals(0, expect(get(billing.origin(), ME + "?status=PAID", token), 200).required("items").size());
        assertError(get(billing.origin(), ME + "?size=101", token), 400, "INVALID_REQUEST");
        assertError(get(billing.origin(), ME + "?status=NOT_A_STATUS", token), 400, "INVALID_REQUEST");
        assertError(get(billing.origin(), ADMIN, finance), 400, "INVALID_REQUEST");
        var first = expect(get(billing.origin(), ADMIN + "?termId=" + term + "&size=1", finance), 200);
        var second = expect(get(billing.origin(), ADMIN + "?termId=" + term + "&page=1&size=1", finance), 200);
        assertEquals(2, first.required("totalElements").asInt());
        assertEquals(2, second.required("totalPages").asInt());
        assertEquals(Set.of(owner.toString(), other.toString()), Set.of(first.at("/items/0/studentId").asString(),
                second.at("/items/0/studentId").asString()));
        assertEquals(0, expect(get(billing.origin(), ADMIN + "?termId=" + term + "&page=9007199254740991", finance), 200)
                .required("items").size());
        assertFalse(Files.readString(billing.log()).contains(token));
    }

    @Test
    void dependencyUnavailableTimeoutAndLocalDbFailureReturn503() throws Exception {
        String token = fixture.apps.foundation().studentToken();
        var release = new CountDownLatch(1);
        var requests = new java.util.concurrent.atomic.AtomicInteger();
        HttpServer faults = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        faults.createContext("/internal/v1/students/by-sub/", req -> {
            try (req) {
                if (requests.incrementAndGet() == 1) req.sendResponseHeaders(503, -1);
                else release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        faults.start();
        try {
            var degraded = launch("http://127.0.0.1:" + faults.getAddress().getPort());
            assertError(get(degraded.origin(), ME, token), 503, "DEPENDENCY_UNAVAILABLE");
            assertError(get(degraded.origin(), ME, token), 503, "DEPENDENCY_UNAVAILABLE");
            assertEquals(2, requests.get());
        } finally {
            release.countDown();
            faults.stop(0);
        }
        fixture.execute("REVOKE SELECT ON invoices FROM billing_runtime");
        try {
            assertError(get(billing.origin(), ME, token), 503, "DEPENDENCY_UNAVAILABLE");
        } finally {
            fixture.execute("GRANT SELECT ON invoices TO billing_runtime");
        }
    }

    private static S1Applications.Application launch(String studentUrl) throws Exception {
        return fixture.launch("http://127.0.0.1:1", Map.of("SDU_BILLING_STUDENT_BASE_URL", studentUrl));
    }

    private static UUID term() throws Exception {
        UUID term = UUID.randomUUID();
        consume(event(OPEN, lifecycle(term, fixture.policy(term, 450000), false, 3, 450000)));
        return term;
    }

    private static UUID studentId(String token) throws Exception {
        return UUID.fromString(expect(get(student.origin(), "/api/v1/me", token), 200).required("studentId").asString());
    }

    private static void consume(ObjectNode event) throws Exception {
        fixture.publish(event);
        fixture.awaitReceipt(event);
    }

    static HttpResponse<String> get(URI service, String path, String token) throws Exception {
        return call(service, "GET", path, token, null, null);
    }

    static HttpResponse<String> call(URI service, String method, String path, String token, String body, UUID key) throws Exception {
        var request = HttpRequest.newBuilder(service.resolve(path)).timeout(Duration.ofSeconds(10));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (key != null) request.header("Idempotency-Key", key.toString());
        if (body != null) request.header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    static JsonNode expect(HttpResponse<String> response, int status) {
        assertEquals(status, response.statusCode(), response.body());
        return status == 204 ? null : JSON.readTree(response.body());
    }

    private static void assertError(HttpResponse<String> response, int status, String code) {
        var error = expect(response, status);
        assertEquals(code, error.required("code").asString());
        assertEquals(Set.of("code", "message", "traceId"), Set.copyOf(error.propertyNames()));
    }
}
