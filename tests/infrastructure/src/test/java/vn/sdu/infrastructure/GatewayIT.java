package vn.sdu.infrastructure;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;

class GatewayIT {
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private static final String REGISTRATIONS = "/api/v1/registrations";
    private static final String TERMS = "/api/v1/admin/terms";
    private static final String SECTION = "38000000-0000-4000-8000-000000000001";
    @TempDir static Path directory;
    private static S1Applications apps;
    private static S1Applications.Application gateway;
    private static URI enrollmentOrigin;
    private static String student;
    private static String academic;
    private static String finance;

    @BeforeAll
    static void start() throws Exception {
        apps = new S1Applications(directory);
        apps.start(shortTokenRealm());
        var studentApp = apps.launch("student", Map.of());
        var enrollment = apps.launch("enrollment", Map.of(
                "SDU_ENROLLMENT_STUDENT_BASE_URL", studentApp.origin().toString(),
                "SDU_ENROLLMENT_CLIENT_SECRET_FILE", apps.serviceSecret("enrollment").toString()));
        enrollmentOrigin = enrollment.origin();
        var catalog = apps.launch("catalog", Map.of());
        var billing = apps.launch("billing", Map.of());
        gateway = apps.launchGateway(Map.of(
                "SDU_GATEWAY_STUDENT_BASE_URL", studentApp.origin().toString(),
                "SDU_GATEWAY_ENROLLMENT_BASE_URL", enrollment.origin().toString(),
                "SDU_GATEWAY_CATALOG_BASE_URL", catalog.origin().toString(),
                "SDU_GATEWAY_BILLING_BASE_URL", billing.origin().toString()));
    }

    @AfterAll
    static void stop() throws Exception {
        if (apps != null) apps.close();
    }

    @BeforeEach
    void freshUserTokens() throws Exception {
        student = apps.foundation().studentToken();
        academic = apps.foundation().academicAdminToken();
        finance = apps.foundation().financeAdminToken();
    }

    @Test
    void registrationRoutesEnrollment() throws Exception {
        // Invalid JSON proves the actual owner handles the forwarded mutation.
        var response = request("POST", REGISTRATIONS, student, "{}", Map.of("Idempotency-Key", key()));
        assertError(400, "INVALID_REQUEST", response);
        assertError(403, "FORBIDDEN", request("POST", REGISTRATIONS, academic, "{}", Map.of()));
        assertError(404, "RESOURCE_NOT_FOUND", request("DELETE", REGISTRATIONS + "/" + key(), student, null, Map.of()));
    }

    @Test
    void feeRoutesBilling() throws Exception {
        String termId = key();
        String path = TERMS + "/" + termId + "/fee-policy";
        String body = "{\"unitPriceVnd\":450000,\"currency\":\"VND\"}";
        var response = request("PUT", path, finance, body, Map.of("X-Actor-Subject", "untrusted-actor"));
        assertEquals(201, response.statusCode(), response.body());
        var policy = JSON.readTree(response.body());
        assertEquals(termId, policy.required("termId").asString());
        assertEquals("\"1\"", response.headers().firstValue("ETag").orElseThrow());
        assertError(403, "FORBIDDEN", request("PUT", path, academic, body, Map.of()));
        assertEquals(1L, apps.scalar("billing", "SELECT count(*) FROM term_fee_policies WHERE term_id=?", termId));
        String subject = JSON.readTree(Base64.getUrlDecoder().decode(finance.split("\\.")[1])).required("sub").asString();
        assertEquals(subject, apps.scalar("billing", "SELECT actor_subject FROM audit_records WHERE resource_id=?",
                policy.required("feePolicyId").asString()));
    }

    @Test
    void availabilityRoutesEnrollment() throws Exception {
        String path = "/api/v1/sections/" + SECTION + "/availability";
        assertError(404, "RESOURCE_NOT_FOUND", request("GET", path, student, null, Map.of()));
        assertError(404, "RESOURCE_NOT_FOUND", request("GET", path, academic, null, Map.of()));
        assertError(403, "FORBIDDEN", request("GET", path, finance, null, Map.of()));
        assertEquals(200, request("GET", "/api/v1/terms", academic, null, Map.of()).statusCode());
        assertEquals(403, request("GET", "/api/v1/admin/courses/" + key(), academic, null, Map.of()).statusCode());
        assertError(403, "FORBIDDEN", request("GET", "/api/v1/invoices/" + key() + "/sync-status", student, null, Map.of()));
    }

    @Test
    void internalDenied() throws Exception {
        String service = apps.foundation().serviceToken("catalog", "enrollment.term.read");
        String mutationScope = apps.foundation().serviceToken("catalog", "enrollment.term.manage");
        String path = "/internal/v1/terms/" + key() + "/registration-status";
        assertError(403, "FORBIDDEN", request("GET", path, student, null, Map.of()));
        assertError(401, "INVALID_TOKEN", request("GET", path, service, null, Map.of()));
        assertError(403, "FORBIDDEN", request(enrollmentOrigin, "GET", path, student, null, Map.of()));
        assertError(403, "FORBIDDEN", request(enrollmentOrigin, "GET", path, mutationScope, null, Map.of()));
        assertError(404, "RESOURCE_NOT_FOUND", request(enrollmentOrigin, "GET", path, service, null, Map.of()));
    }

    @Test
    void wrongAud401() throws Exception {
        assertError(401, "INVALID_TOKEN", request("GET", "/api/v1/me", apps.foundation().serviceToken(), null, Map.of()));
        assertError(401, "UNAUTHENTICATED", request("GET", "/api/v1/me", null, null, Map.of("X-Student-Id", key())));
    }

    @Test
    void expired401() throws Exception {
        String token = student;
        var claims = JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
        Instant expires = Instant.ofEpochSecond(claims.required("exp").asLong());
        assertTrue(expires.isBefore(Instant.now().plusSeconds(35)), "Expected a short-lived Keycloak token");
        assertEquals(200, request("GET", "/api/v1/me", token, null, Map.of()).statusCode());
        Duration remaining = Duration.between(Instant.now(), expires.plusMillis(100));
        if (remaining.isPositive()) Thread.sleep(remaining);
        assertError(401, "INVALID_TOKEN", request("GET", "/api/v1/me", token, null, Map.of()));
    }

    @Test
    void oversize413() throws Exception {
        assertError(413, "REQUEST_TOO_LARGE", request("POST", REGISTRATIONS, student, " ".repeat(65_537), Map.of()));
        String limit = "{" + " ".repeat(65_534) + "}";
        assertError(400, "INVALID_REQUEST", request("POST", REGISTRATIONS, student, limit, Map.of("Idempotency-Key", key())));
    }

    @Test
    void foreignStudentId400() throws Exception {
        String foreign = key();
        String body = "{\"sectionId\":\"" + SECTION + "\",\"studentId\":\"" + foreign + "\"}";
        var response = request("POST", REGISTRATIONS, student, body, Map.of(
                "Idempotency-Key", key(), "X-Student-Id", foreign));
        assertError(400, "INVALID_REQUEST", response);
        assertEquals(0L, apps.scalar("enrollment", "SELECT count(*) FROM registrations WHERE student_id=?", foreign));
        var profile = request("GET", "/api/v1/me", student, null, Map.of());
        var spoofed = request("GET", "/api/v1/me", student, null, Map.of("X-Student-Id", foreign));
        assertEquals(200, profile.statusCode());
        assertEquals(200, spoofed.statusCode());
        assertEquals(JSON.readTree(profile.body()), JSON.readTree(spoofed.body()));
    }

    @Test
    void noSecretsInLogs() throws Exception {
        String secret = "fake-password-" + key();
        String moodle = "fake-moodle-token-" + key();
        var response = request("POST", REGISTRATIONS, student,
                "{\"password\":\"" + secret + "\",\"wstoken\":\"" + moodle + "\"}", Map.of(
                        "Idempotency-Key", key(), "Cookie", "session=" + secret));
        assertError(400, "INVALID_REQUEST", response);
        for (var log : apps.logs()) {
            String text = Files.readString(log);
            for (String value : List.of(student, secret, moodle)) {
                assertFalse(text.contains(value), () -> "Confidential value in " + log.getFileName());
            }
        }
    }

    @Test
    void corsAllowsConfiguredOrigin() throws Exception {
        var allowed = request("OPTIONS", REGISTRATIONS, null, null, Map.of(
                "Origin", apps.foundation().origin(), "Access-Control-Request-Method", "POST",
                "Access-Control-Request-Headers", "Authorization, Content-Type, Idempotency-Key"));
        assertEquals(200, allowed.statusCode());
        assertEquals(apps.foundation().origin(), allowed.headers().firstValue("Access-Control-Allow-Origin").orElseThrow());
        assertEquals(403, request("OPTIONS", REGISTRATIONS, null, null, Map.of(
                "Origin", "https://foreign.example", "Access-Control-Request-Method", "POST")).statusCode());
    }

    @Test
    void rateLimitsPerPrincipal() throws Exception {
        String secondStudent = apps.foundation().studentToken("sdu-test-student-002");
        for (int i = 0; i < 10; i++) {
            assertError(400, "INVALID_REQUEST", request("POST", REGISTRATIONS, secondStudent, "{}",
                    Map.of("Idempotency-Key", key())));
        }
        assertError(429, "RATE_LIMIT_EXCEEDED", request("POST", REGISTRATIONS, secondStudent, "{}", Map.of()));

        for (int i = 0; i < 30; i++) {
            assertError(400, "INVALID_REQUEST", request("POST", TERMS, academic, "{}", Map.of()));
        }
        assertError(429, "RATE_LIMIT_EXCEEDED", request("POST", TERMS, academic, "{}", Map.of()));

        for (int i = 0; i < 120; i++) {
            assertEquals(200, request("GET", "/api/v1/me", secondStudent, null, Map.of()).statusCode());
        }
        assertError(429, "RATE_LIMIT_EXCEEDED", request("GET", "/api/v1/me", secondStudent, null, Map.of()));
        assertEquals(200, request("GET", "/api/v1/me", student, null, Map.of()).statusCode());
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private static Path shortTokenRealm() {
        var source = Path.of(System.getProperty("sdu.repository.root"), "infra/keycloak/sdu-realm.json");
        var realm = JSON.readTree(source.toFile());
        var web = realm.required("clients").valueStream().filter(client -> "sdu-web".equals(client.path("clientId").asString()))
                .findFirst().orElseThrow();
        ((ObjectNode) web.required("attributes")).put("access.token.lifespan", "30");
        var fixture = directory.resolve("expiry-realm.json");
        JSON.writeValue(fixture.toFile(), realm);
        return fixture;
    }

    private static void assertError(int status, String code, HttpResponse<String> response) {
        assertEquals(status, response.statusCode(), response.body());
        assertEquals(code, JSON.readTree(response.body()).required("code").asString());
    }

    private static HttpResponse<String> request(String method, String path, String token, String body,
                                                Map<String, String> headers) throws Exception {
        return request(gateway.origin(), method, path, token, body, headers);
    }

    private static HttpResponse<String> request(URI origin, String method, String path, String token, String body,
                                                Map<String, String> headers) throws Exception {
        var request = HttpRequest.newBuilder(origin.resolve(path)).timeout(Duration.ofSeconds(10));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json");
        headers.forEach(request::header);
        return HTTP.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
