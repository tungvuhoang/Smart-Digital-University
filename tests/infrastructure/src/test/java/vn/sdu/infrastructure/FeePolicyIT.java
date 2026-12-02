package vn.sdu.infrastructure;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class FeePolicyIT {
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    private static final String FREEZE = "{\"manifestVersion\":1}";
    private static PostgreSQLContainer<?> postgres;
    private static FoundationCompose foundation;
    private static Process billing;
    private static URI origin;
    private static String url;
    private static String migrationPassword;
    private static String finance;
    private static String freeze;
    private static String read;

    @TempDir
    static Path directory;

    @BeforeAll
    static void start() throws Exception {
        Path root = Path.of(System.getProperty("sdu.repository.root"));
        Path module = root.resolve("services/billing");
        Path jar = module.resolve("target/billing-service-0.1.0-SNAPSHOT.jar");
        assertTrue(Files.isRegularFile(jar), "Billing service must have an executable artifact");
        Path passwords = Files.createDirectory(directory.resolve("db"));
        for (String owner : List.of("student", "catalog", "enrollment", "billing", "analytics", "integration",
                "legacy_accounting", "keycloak")) {
            for (String access : List.of("migration", "runtime")) {
                Files.writeString(passwords.resolve(owner + "_" + access), UUID.randomUUID().toString());
            }
        }
        postgres = new PostgreSQLContainer<>(LockedImages.postgres()).withDatabaseName("postgres")
                .withUsername("sdu_admin").withPassword(UUID.randomUUID().toString())
                .withCopyFileToContainer(MountableFile.forHostPath(root.resolve("infra/sql/bootstrap.sh"), 0755),
                        "/docker-entrypoint-initdb.d/10-sdu-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(passwords), "/run/secrets/sdu-db")
                .withEnv("SDU_DB_PASSWORD_DIR", "/run/secrets/sdu-db");
        postgres.start();
        url = "jdbc:postgresql://%s:%d/billing_db".formatted(postgres.getHost(), postgres.getMappedPort(5432));
        migrationPassword = Files.readString(passwords.resolve("billing_migration"));
        var flyway = Flyway.configure().dataSource(url, "billing_migration", migrationPassword)
                .locations("filesystem:" + module.resolve("src/main/resources/db/migration")).load();
        flyway.migrate();
        flyway.validate();
        foundation = new FoundationCompose(Files.createDirectory(directory.resolve("foundation")));
        foundation.up();
        finance = foundation.financeAdminToken();
        freeze = foundation.serviceToken("catalog", "billing.fee-policy.freeze");
        read = foundation.serviceToken("catalog", "billing.fee-policy.read");
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        origin = URI.create("http://localhost:" + port);
        var journal = directory.resolve("billing.log");
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", jar.toString(), "--server.port=" + port)
                .redirectErrorStream(true).redirectOutput(journal.toFile());
        var env = command.environment();
        env.put("SDU_BILLING_JDBC_URL", url);
        env.put("SDU_BILLING_DB_PASSWORD_FILE", passwords.resolve("billing_runtime").toString());
        env.put("SDU_BILLING_ISSUER", foundation.issuer());
        env.put("SDU_BILLING_JWKS_URI", foundation.issuer() + "/protocol/openid-connect/certs");
        env.put("SDU_BILLING_ISSUER_CA", directory.resolve("foundation/tls/issuer-ca.pem").toUri().toString());
        billing = command.start();
        var deadline = Instant.now().plusSeconds(25);
        while (billing.isAlive() && Instant.now().isBefore(deadline)) {
            try {
                if (send("PUT", policy(UUID.randomUUID()), null, null, null, price(450000)).statusCode() == 401) {
                    return;
                }
            } catch (java.io.IOException notListening) {
                // Retry while the service starts.
            }
            Thread.sleep(200);
        }
        fail("Billing service did not start: " + Files.readString(journal));
    }

    @AfterAll
    static void stop() throws Exception {
        try {
            if (billing != null) {
                billing.destroy();
                if (!billing.waitFor(5, TimeUnit.SECONDS)) {
                    billing.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
                }
            }
        } finally {
            try {
                if (postgres != null) postgres.stop();
            } finally {
                if (foundation != null) foundation.close();
            }
        }
    }

    @Test
    void defaultFreeze() throws Exception {
        var term = UUID.randomUUID();
        var trace = UUID.randomUUID();
        assertError(send("GET", internal(term), read, null, null, null), 404, "RESOURCE_NOT_FOUND");
        var body = result(send("POST", internal(term) + "/freeze", freeze, null, trace, FREEZE), 200);
        assertEquals(term.toString(), body.required("termId").asString());
        assertEquals("FROZEN", body.required("status").asString());
        assertEquals("VND", body.required("currency").asString());
        assertEquals(450000, body.required("unitPriceVnd").asLong());
        assertEquals(1, body.required("version").asLong());
        Instant.parse(body.required("frozenAt").asString());
        assertEquals(body, result(send("GET", internal(term), read, null, null, null), 200));
        assertAudit(trace, freeze, body.required("feePolicyId").asString(), "SUCCESS", null);
    }

    @Test
    void sameFreezeResponse() throws Exception {
        var term = UUID.randomUUID();
        var created = result(send("PUT", policy(term), finance, null, null, price(510000)), 201);
        var first = send("POST", internal(term) + "/freeze", freeze, null, null, FREEZE);
        var second = send("POST", internal(term) + "/freeze", freeze, null, null, FREEZE);
        assertEquals(first.body(), second.body());
        var frozen = result(first, 200);
        assertEquals(created.required("feePolicyId"), frozen.required("feePolicyId"));
        assertEquals(510000, frozen.required("unitPriceVnd").asLong());
        assertEquals(2, frozen.required("version").asLong());
    }

    @Test
    void cannotEditFrozen() throws Exception {
        var term = UUID.randomUUID();
        var trace = UUID.randomUUID();
        var frozen = result(send("POST", internal(term) + "/freeze", freeze, null, null, FREEZE), 200);
        assertError(send("PUT", policy(term), finance, null, trace, price(500000)), 409, "IMMUTABLE_RESOURCE");
        assertAudit(trace, finance, frozen.required("feePolicyId").asString(), "REJECTED", "IMMUTABLE_RESOURCE");
        assertEquals(frozen, result(send("GET", internal(term), read, null, null, null), 200));
        try (var db = db(); var statement = db.prepareStatement(
                "UPDATE term_fee_policies SET unit_price_vnd = unit_price_vnd + 1 WHERE term_id = ?")) {
            statement.setObject(1, term);
            assertEquals("23514", assertThrows(java.sql.SQLException.class, statement::executeUpdate).getSQLState());
        }
    }

    @Test
    void concurrentPutFreeze() throws Exception {
        var term = UUID.randomUUID();
        result(send("PUT", policy(term), finance, null, null, price(490000)), 201);
        // Hold the policy row until both requests wait in PostgreSQL, then release it.
        try (var db = db(); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            db.setAutoCommit(false);
            try (var lock = db.prepareStatement("SELECT 1 FROM term_fee_policies WHERE term_id = ? FOR UPDATE")) {
                lock.setObject(1, term);
                lock.executeQuery().close();
            }
            var put = pool.submit(() -> send("PUT", policy(term), finance, "\"1\"", null, price(500000)));
            var seal = pool.submit(() -> send("POST", internal(term) + "/freeze", freeze, null, null, FREEZE));
            try {
                var deadline = Instant.now().plusMillis(850);
                int waiting = 0;
                try (var observer = DriverManager.getConnection(postgres.getJdbcUrl(),
                        postgres.getUsername(), postgres.getPassword()); var state = observer.createStatement()) {
                    while (Instant.now().isBefore(deadline)) {
                        try (var rows = state.executeQuery("""
                                SELECT count(*) FROM pg_stat_activity
                                WHERE usename = 'billing_runtime' AND wait_event_type = 'Lock'
                                """)) {
                            rows.next();
                            waiting = rows.getInt(1);
                        }
                        if (waiting == 2) break;
                        Thread.sleep(10);
                    }
                }
                assertEquals(2, waiting);
            } finally {
                db.rollback();
            }
            var updated = put.get(8, TimeUnit.SECONDS);
            assertTrue(List.of(200, 409).contains(updated.statusCode()), updated.body());
            var frozen = result(seal.get(8, TimeUnit.SECONDS), 200);
            assertEquals(updated.statusCode() == 200 ? 500000 : 490000, frozen.required("unitPriceVnd").asLong());
            assertEquals(updated.statusCode() == 200 ? 3 : 2, frozen.required("version").asLong());
            assertEquals(frozen, result(send("GET", internal(term), read, null, null, null), 200));
        }
    }

    @Test
    void unsafeAmountRejected() throws Exception {
        var term = UUID.randomUUID();
        for (String amount : List.of("0", "-1", "375299968947542", "9223372036854775808")) {
            assertError(send("PUT", policy(term), finance, null, null,
                    "{\"unitPriceVnd\":" + amount + ",\"currency\":\"VND\"}"), 422, "INVALID_BUSINESS_CONFIGURATION");
        }
        assertError(send("PUT", policy(term), finance, null, null,
                "{\"unitPriceVnd\":1,\"currency\":\"VND\",\"extra\":true}"), 400, "INVALID_REQUEST");
        assertError(send("GET", internal(term), read, null, null, null), 404, "RESOURCE_NOT_FOUND");
    }

    @Test
    void draftEtagAndScopes() throws Exception {
        var term = UUID.randomUUID();
        var trace = UUID.randomUUID();
        var created = send("PUT", policy(term), finance, null, trace, price(500000));
        var body = result(created, 201);
        assertEquals("\"1\"", created.headers().firstValue("ETag").orElseThrow());
        assertAudit(trace, finance, body.required("feePolicyId").asString(), "SUCCESS", null);
        assertError(send("PUT", policy(term), finance, null, null, price(510000)), 428, "PRECONDITION_REQUIRED");
        assertError(send("PUT", policy(term), finance, "\"2\"", null, price(510000)), 412, "VERSION_MISMATCH");
        var updated = send("PUT", policy(term), finance, "\"1\"", null, price(510000));
        assertEquals(2, result(updated, 200).required("version").asLong());
        assertEquals("\"2\"", updated.headers().firstValue("ETag").orElseThrow());
        assertError(send("POST", internal(term) + "/freeze", finance, null, null, FREEZE), 403, "FORBIDDEN");
        assertError(send("POST", internal(term) + "/freeze", read, null, null, FREEZE), 403, "FORBIDDEN");
        assertError(send("GET", internal(term), freeze, null, null, null), 403, "FORBIDDEN");
        assertError(send("PUT", policy(term), freeze, null, null, price(510000)), 403, "FORBIDDEN");
        assertError(send("PUT", policy(term), foundation.academicAdminToken(), null, null, price(510000)),
                403, "FORBIDDEN");
        assertError(send("POST", internal(term) + "/freeze", freeze, null, null, "{\"manifestVersion\":2}"),
                422, "INVALID_BUSINESS_CONFIGURATION");
        assertEquals("DRAFT", result(send("GET", internal(term), read, null, null, null), 200)
                .required("status").asString());
    }

    @Test
    void auditFailureRollsBackPutAndFreeze() throws Exception {
        var draftTerm = UUID.randomUUID();
        var absentTerm = UUID.randomUUID();
        var trace = UUID.randomUUID();
        var draft = result(send("PUT", policy(draftTerm), finance, null, null, price(500000)), 201);
        try (var db = db(); var sql = db.createStatement()) {
            sql.execute("ALTER TABLE audit_records ADD CONSTRAINT reject_test_audit CHECK (correlation_id <> '%s')"
                    .formatted(trace));
            try {
                assertError(send("PUT", policy(absentTerm), finance, null, trace, price(510000)), 500, "INTERNAL_ERROR");
                assertError(send("PUT", policy(draftTerm), finance, "\"1\"", trace, price(510000)), 500, "INTERNAL_ERROR");
                assertError(send("POST", internal(draftTerm) + "/freeze", freeze, null, trace, FREEZE),
                        500, "INTERNAL_ERROR");
                assertError(send("POST", internal(absentTerm) + "/freeze", freeze, null, trace, FREEZE),
                        500, "INTERNAL_ERROR");
                assertEquals(draft, result(send("GET", internal(draftTerm), read, null, null, null), 200));
                assertError(send("GET", internal(absentTerm), read, null, null, null), 404, "RESOURCE_NOT_FOUND");
            } finally {
                sql.execute("ALTER TABLE audit_records DROP CONSTRAINT reject_test_audit");
            }
        }
    }

    @Test
    void databaseUnavailableReturnsRedactedError() throws Exception {
        var trace = UUID.randomUUID();
        try (var admin = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()); var sql = admin.createStatement()) {
            sql.execute("ALTER ROLE billing_runtime NOLOGIN");
            try {
                assertError(send("PUT", policy(UUID.randomUUID()), finance, null, trace, price(531234)),
                        503, "DEPENDENCY_UNAVAILABLE");
            } finally {
                sql.execute("ALTER ROLE billing_runtime LOGIN");
            }
        }
        var journal = Files.readString(directory.resolve("billing.log"));
        assertTrue(journal.contains("correlationId=" + trace + " code=DEPENDENCY_UNAVAILABLE"));
        assertFalse(journal.contains("531234"));
        assertFalse(journal.contains(finance));
        assertFalse(journal.contains(Files.readString(directory.resolve("db/billing_runtime"))));
    }

    private static void assertAudit(UUID trace, String actorToken, String resourceId, String outcome, String reason)
            throws Exception {
        var claims = JSON.readTree(Base64.getUrlDecoder().decode(actorToken.split("\\.")[1]));
        try (var db = db(); var sql = db.prepareStatement("""
                SELECT actor_issuer, actor_subject, resource_id::text, action, outcome, reason, created_at
                FROM audit_records WHERE correlation_id = ?
                """)) {
            sql.setObject(1, trace);
            try (var audit = sql.executeQuery()) {
                assertTrue(audit.next());
                assertEquals(claims.required("iss").asString(), audit.getString(1));
                assertEquals(claims.required("sub").asString(), audit.getString(2));
                assertEquals(resourceId, audit.getString(3));
                assertFalse(audit.getString(4).isBlank());
                assertEquals(outcome, audit.getString(5));
                assertEquals(reason, audit.getString(6));
                assertNotNull(audit.getTimestamp(7));
                assertFalse(audit.next());
            }
        }
    }

    private static Connection db() throws Exception {
        return DriverManager.getConnection(url, "billing_migration", migrationPassword);
    }

    private static HttpResponse<String> send(String method, String path, String token, String etag, UUID trace,
                                             String body) throws Exception {
        var request = HttpRequest.newBuilder(origin.resolve(path)).timeout(Duration.ofSeconds(8))
                .header("X-Actor-Subject", "untrusted-actor");
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (etag != null) request.header("If-Match", etag);
        if (trace != null) request.header("X-Correlation-Id", trace.toString());
        if (body != null) request.header("Content-Type", "application/json");
        return HTTP.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode result(HttpResponse<String> response, int status) {
        assertEquals(status, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    private static void assertError(HttpResponse<String> response, int status, String code) {
        assertEquals(code, result(response, status).required("code").asString());
    }

    private static String price(long amount) {
        return "{\"unitPriceVnd\":" + amount + ",\"currency\":\"VND\"}";
    }

    private static String policy(UUID term) {
        return "/api/v1/admin/terms/" + term + "/fee-policy";
    }

    private static String internal(UUID term) {
        return "/internal/v1/terms/" + term + "/fee-policy";
    }
}
