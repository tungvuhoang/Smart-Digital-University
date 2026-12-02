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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CatalogAdminIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final String TERMS = "/api/v1/admin/terms";
    private static final String COURSES = "/api/v1/admin/courses";
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private static FoundationCompose foundation;
    private static PostgreSQLContainer<?> postgres;
    private static Process catalog;
    private static URI origin;
    private static String issuer;
    private static String url;
    private static String migrationPassword;
    private static String admin;
    private static String adminSubject;

    @TempDir
    static Path directory;

    @BeforeAll
    static void start() throws Exception {
        Path passwords = Files.createDirectory(directory.resolve("db"));
        for (String owner : List.of("student", "catalog", "enrollment", "billing", "analytics", "integration",
                "legacy_accounting", "keycloak")) {
            for (String access : List.of("migration", "runtime")) {
                Files.writeString(passwords.resolve(owner + "_" + access), UUID.randomUUID().toString());
            }
        }
        postgres = new PostgreSQLContainer<>(LockedImages.postgres()).withDatabaseName("postgres")
                .withUsername("sdu_admin").withPassword(UUID.randomUUID().toString())
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/sql/bootstrap.sh"), 0755),
                        "/docker-entrypoint-initdb.d/10-sdu-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(passwords), "/run/secrets/sdu-db")
                .withEnv("SDU_DB_PASSWORD_DIR", "/run/secrets/sdu-db");
        postgres.start();
        url = "jdbc:postgresql://%s:%d/catalog_db".formatted(postgres.getHost(), postgres.getMappedPort(5432));
        migrationPassword = Files.readString(passwords.resolve("catalog_migration"));
        Path module = ROOT.resolve("services/catalog");
        Flyway.configure().dataSource(url, "catalog_migration", migrationPassword)
                .locations("filesystem:" + module.resolve("src/main/resources/db/migration")).load().migrate();
        foundation = new FoundationCompose(Files.createDirectory(directory.resolve("foundation")));
        foundation.up();
        issuer = foundation.issuer();
        admin = foundation.academicAdminToken();
        adminSubject = JSON.readTree(Base64.getUrlDecoder().decode(admin.split("\\.")[1])).required("sub").asString();

        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        origin = URI.create("http://localhost:" + port);
        var executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var journal = directory.resolve("catalog.log");
        var command = new ProcessBuilder(executable, "-jar",
                module.resolve("target/catalog-service-0.1.0-SNAPSHOT.jar").toString(), "--server.port=" + port)
                .redirectErrorStream(true).redirectOutput(journal.toFile());
        var env = command.environment();
        env.put("SDU_CATALOG_JDBC_URL", url);
        env.put("SDU_CATALOG_DB_PASSWORD_FILE", passwords.resolve("catalog_runtime").toString());
        env.put("SDU_CATALOG_ISSUER", issuer);
        env.put("SDU_CATALOG_JWKS_URI", issuer + "/protocol/openid-connect/certs");
        env.put("SDU_CATALOG_ISSUER_CA", directory.resolve("foundation/tls/issuer-ca.pem").toUri().toString());
        catalog = command.start();
        var deadline = Instant.now().plusSeconds(25);
        while (catalog.isAlive() && Instant.now().isBefore(deadline)) {
            try {
                if (send("POST", TERMS, null, null, null, "{}").statusCode() == 401) {
                    return;
                }
            } catch (java.io.IOException notListening) {
                // Retry against the real HTTP server until startup completes.
            }
            Thread.sleep(200);
        }
        throw new AssertionError("Catalog service did not start: " + Files.readString(journal));
    }

    @AfterAll
    static void stop() throws Exception {
        try {
            if (catalog != null) {
                catalog.destroy();
                if (!catalog.waitFor(5, TimeUnit.SECONDS)) {
                    catalog.destroyForcibly();
                }
            }
        } finally {
            try {
                if (postgres != null) {
                    postgres.stop();
                }
            } finally {
                if (foundation != null) {
                    foundation.close();
                }
            }
        }
    }

    @Test
    void createTerm() throws Exception {
        var trace = UUID.randomUUID();
        var response = post(TERMS, trace, term(UUID.randomUUID().toString()));
        var term = result(response, 201, 1);
        assertEquals("DRAFT", term.required("preparationStatus").asString());
        assertTrue(term.required("registrationStatus").isNull());
        assertTrue(response.headers().firstValue("Location").isEmpty());
        UUID id = UUID.fromString(term.required("termId").asString());
        assertAudit(trace, id, "TERM_CREATE", "SUCCESS", null);
        var update = UUID.randomUUID();
        var updated = result(send("PATCH", TERMS + "/" + id, admin, "\"1\"", update, "{\"name\":\"Updated\"}"),
                200, 2);
        assertEquals("Updated", updated.required("name").asString());
        assertAudit(update, id, "TERM_UPDATE", "SUCCESS", null);
    }

    @Test
    void rejectInvalidDates() throws Exception {
        var trace = UUID.randomUUID();
        String body = term(UUID.randomUUID().toString()).replace("2027-01-03", "2027-01-01");
        assertError(post(TERMS, trace, body), 422, "INVALID_BUSINESS_CONFIGURATION");
        assertAudit(trace, null, "TERM_CREATE", "REJECTED", "INVALID_BUSINESS_CONFIGURATION");
    }

    @Test
    void courseCreditsBound() throws Exception {
        var trace = UUID.randomUUID();
        assertError(post(COURSES, trace, course(UUID.randomUUID().toString(), 7)), 422,
                "INVALID_BUSINESS_CONFIGURATION");
        assertAudit(trace, null, "COURSE_CREATE", "REJECTED", "INVALID_BUSINESS_CONFIGURATION");
        var create = UUID.randomUUID();
        var course = result(post(COURSES, create, course(UUID.randomUUID().toString(), 1)), 201, 1);
        var id = UUID.fromString(course.required("courseId").asString());
        assertAudit(create, id, "COURSE_CREATE", "SUCCESS", null);
        var change = UUID.randomUUID();
        var updated = result(send("PATCH", COURSES + "/" + id, admin, "\"1\"", change, "{\"defaultCredits\":6}"),
                200, 2);
        assertEquals(6, updated.required("defaultCredits").asInt());
        assertAudit(change, id, "COURSE_UPDATE", "SUCCESS", null);
    }

    @Test
    void duplicateCode409() throws Exception {
        var code = UUID.randomUUID().toString();
        for (String path : List.of(TERMS, COURSES)) {
            String body = path.equals(TERMS) ? term(code) : course(code, 3);
            result(post(path, UUID.randomUUID(), body), 201, 1);
            var duplicate = UUID.randomUUID();
            assertError(post(path, duplicate, body), 409, "DUPLICATE_CODE");
            assertAudit(duplicate, null, path.equals(TERMS) ? "TERM_CREATE" : "COURSE_CREATE",
                    "REJECTED", "DUPLICATE_CODE");
        }
    }

    @Test
    void staleETag412() throws Exception {
        var course = result(post(COURSES, UUID.randomUUID(), course(UUID.randomUUID().toString(), 3)), 201, 1);
        var id = UUID.fromString(course.required("courseId").asString());
        var trace = UUID.randomUUID();
        assertError(send("PATCH", COURSES + "/" + id, admin, "\"2\"", trace, "{\"name\":\"Wrong\"}"),
                412, "VERSION_MISMATCH");
        assertAudit(trace, id, "COURSE_UPDATE", "REJECTED", "VERSION_MISMATCH");
    }

    @Test
    void missingETag428() throws Exception {
        var term = result(post(TERMS, UUID.randomUUID(), term(UUID.randomUUID().toString())), 201, 1);
        var id = UUID.fromString(term.required("termId").asString());
        var trace = UUID.randomUUID();
        assertError(send("PATCH", TERMS + "/" + id, admin, null, trace, "{\"name\":\"Wrong\"}"),
                428, "PRECONDITION_REQUIRED");
        assertAudit(trace, id, "TERM_UPDATE", "REJECTED", "PRECONDITION_REQUIRED");
    }

    @Test
    void auditFailureRollsBackCreateAndPatch() throws Exception {
        var trace = UUID.randomUUID();
        try (var db = connection(); var sql = db.createStatement()) {
            sql.execute("ALTER TABLE audit_records ADD CONSTRAINT catalog_test_audit_failure CHECK (correlation_id <> '"
                    + trace + "')");
        }
        var code = UUID.randomUUID().toString();
        assertError(post(TERMS, trace, term(code)), 500, "INTERNAL_ERROR");
        assertEquals(0, count("SELECT count(*) FROM terms WHERE code = ?", code));
        var course = result(post(COURSES, UUID.randomUUID(), course(code, 3)), 201, 1);
        var id = UUID.fromString(course.required("courseId").asString());
        assertError(send("PATCH", COURSES + "/" + id, admin, "\"1\"", trace, "{\"name\":\"Wrong\"}"),
                500, "INTERNAL_ERROR");
        assertEquals(1, count("SELECT count(*) FROM courses WHERE course_id = ? AND version = 1 AND name = 'Course'", id));
        assertEquals(0, count("SELECT count(*) FROM audit_records WHERE correlation_id = ?", trace));
    }

    @Test
    void rejectsUntrustedClientIdentityAndMalformedJson() throws Exception {
        var code = UUID.randomUUID().toString();
        assertError(send("POST", TERMS, foundation.studentToken(), null, UUID.randomUUID(), term(code)),
                403, "FORBIDDEN");
        assertError(post(COURSES, UUID.randomUUID(), "{\"code\":\"D\",\"code\":\"X\",\"name\":\"N\",\"defaultCredits\":3}"),
                400, "INVALID_REQUEST");
        assertError(post(COURSES, UUID.randomUUID(), "{\"code\":\"D\",\"name\":\"N\",\"defaultCredits\":3,\"unknown\":1}"),
                400, "INVALID_REQUEST");
        assertEquals(403, send("DELETE", COURSES + "/" + UUID.randomUUID(), admin, null, null, null).statusCode());
    }

    @Test
    void databaseUnavailableUsesRedacted503() throws Exception {
        var trace = UUID.randomUUID();
        String probe = "catalog-secret-marker-" + UUID.randomUUID();
        try (var db = connection(); var sql = db.createStatement()) {
            sql.execute("REVOKE CONNECT ON DATABASE catalog_db FROM catalog_runtime");
            try {
                assertError(post(COURSES, trace, course(probe, 3)), 503, "DEPENDENCY_UNAVAILABLE");
            } finally {
                sql.execute("GRANT CONNECT ON DATABASE catalog_db TO catalog_runtime");
            }
        }
        String log = Files.readString(directory.resolve("catalog.log"));
        assertTrue(log.contains(trace.toString()));
        assertFalse(log.contains(probe), () -> log.lines().filter(line -> line.contains(probe))
                .map(line -> line.replace(probe, "[redacted]").replace(migrationPassword, "[redacted]"))
                .findFirst().orElse("Request data appeared in the Catalog log"));
        assertFalse(log.contains(migrationPassword));
        assertEquals(0, count("SELECT count(*) FROM audit_records WHERE correlation_id = ?", trace));
    }

    private static Connection connection() throws Exception {
        return DriverManager.getConnection(url, "catalog_migration", migrationPassword);
    }

    private static int count(String sql, Object parameter) throws Exception {
        try (var db = connection(); var query = db.prepareStatement(sql)) {
            query.setObject(1, parameter);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getInt(1);
            }
        }
    }

    private static void assertAudit(UUID trace, UUID resource, String action, String outcome, String reason) throws Exception {
        try (var db = connection(); var query = db.prepareStatement("SELECT * FROM audit_records WHERE correlation_id = ?")) {
            query.setObject(1, trace);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(issuer, rows.getString("actor_issuer"));
                assertEquals(adminSubject, rows.getString("actor_subject"));
                assertEquals(resource, rows.getObject("resource_id", UUID.class));
                assertEquals(action, rows.getString("action"));
                assertEquals(outcome, rows.getString("outcome"));
                assertEquals(reason, rows.getString("reason"));
                assertNotNull(rows.getObject("created_at"));
                assertFalse(rows.next());
            }
        }
    }

    private static HttpResponse<String> post(String path, UUID trace, String body) throws Exception {
        return send("POST", path, admin, null, trace, body);
    }

    private static HttpResponse<String> send(String method, String path, String token, String etag, UUID trace,
                                             String body) throws Exception {
        var request = HttpRequest.newBuilder(origin.resolve(path)).timeout(Duration.ofSeconds(5))
                .header("X-Actor-Issuer", "https://spoofed.example")
                .header("X-Actor-Subject", "spoofed");
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (etag != null) request.header("If-Match", etag);
        if (trace != null) request.header("X-Correlation-Id", trace.toString());
        if (body != null) request.header("Content-Type", "application/json");
        return HTTP.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode result(HttpResponse<String> reply, int status, long version) throws Exception {
        assertEquals(status, reply.statusCode(), reply.body());
        assertEquals("\"" + version + "\"", reply.headers().firstValue("ETag").orElseThrow());
        var result = JSON.readTree(reply.body());
        assertEquals(version, result.required("version").asLong());
        return result;
    }

    private static void assertError(HttpResponse<String> reply, int status, String code) throws Exception {
        assertEquals(status, reply.statusCode(), reply.body());
        assertEquals(code, JSON.readTree(reply.body()).required("code").asString());
    }

    private static String term(String code) {
        return """
                {"code":"%s","name":"Term","registrationOpenAt":"2027-01-01T00:00:00Z",
                 "registrationCloseAt":"2027-01-02T00:00:00Z","paymentDueAt":"2027-01-03T00:00:00Z"}
                """.formatted(code);
    }

    private static String course(String code, int credits) {
        return """
                {"code":"%s","name":"Course","defaultCredits":%d}
                """.formatted(code, credits);
    }
}
