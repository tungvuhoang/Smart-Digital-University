package vn.sdu.infrastructure;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudentApiIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private static final String UUID_SUBJECT = "11000000-0000-4000-8000-000000000001";
    private static final String STUDENT_ID = "12000000-0000-4000-8000-000000000001";
    private static final String INACTIVE_ID = "12000000-0000-4000-8000-000000000101";
    private static final String RESERVED = " ./+%?;\\ ";
    private static FoundationCompose foundation;
    private static PostgreSQLContainer<?> postgres;
    private static Process student;
    private static URI origin;
    private static String issuer;
    private static String userToken;
    private static String identityToken;
    private static String eligibilityToken;
    private static String cohortToken;

    @TempDir
    static Path directory;

    @BeforeAll
    static void startServices() throws Exception {
        foundation = new FoundationCompose(Files.createDirectory(directory.resolve("foundation")));
        issuer = foundation.origin() + "/realms/sdu";

        var secrets = Files.createDirectory(directory.resolve("db"));
        for (String owner : List.of("student", "catalog", "enrollment", "billing", "analytics", "integration",
                "legacy_accounting", "keycloak")) {
            for (String access : List.of("migration", "runtime")) {
                Files.writeString(secrets.resolve(owner + "_" + access), UUID.randomUUID().toString());
            }
        }
        postgres = new PostgreSQLContainer<>(LockedImages.postgres()).withDatabaseName("postgres")
                .withUsername("sdu_admin").withPassword(UUID.randomUUID().toString())
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/sql/bootstrap.sh"), 0755),
                        "/docker-entrypoint-initdb.d/10-sdu-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(secrets), "/run/secrets/sdu-db")
                .withEnv("SDU_DB_PASSWORD_DIR", "/run/secrets/sdu-db");
        postgres.start();
        String url = "jdbc:postgresql://%s:%d/student_db".formatted(postgres.getHost(), postgres.getMappedPort(5432));
        var module = ROOT.resolve("services/student");
        Flyway.configure().dataSource(url, "student_migration", Files.readString(secrets.resolve("student_migration")))
                .locations("filesystem:" + module.resolve("src/main/resources/db/migration")).load().migrate();

        Path jar = module.resolve("target/student-service-0.1.0-SNAPSHOT.jar");
        var manifest = (ObjectNode) JSON.readTree(ROOT.resolve("infra/keycloak/sdu-realm.json").toFile());
        // Exercise a verified STUDENT token without a local identity mapping.
        var fixtures = manifest.required("users").valueStream()
                .filter(user -> !"sdu-test-student-002".equals(user.required("username").asString()))
                .toList();
        var users = manifest.putArray("users");
        fixtures.forEach(users::add);
        for (String sub : List.of("oidc-subject-42", "Oidc-subject-42", "x".repeat(255), RESERVED, "%2F", "/",
                ".", "..")) {
            var fixture = JSON.createObjectNode().put("id", sub).put("username", UUID.randomUUID().toString())
                    .put("firstName", "Fixture").put("lastName", "Student").put("email", "fixture@example.test");
            fixture.putArray("realmRoles").add("STUDENT");
            var attributes = fixture.putObject("attributes");
            attributes.putArray("sdu.fixture.studentId").add(UUID.randomUUID().toString());
            attributes.putArray("sdu.fixture.status").add("ACTIVE");
            users.add(fixture);
        }
        Path manifestFile = directory.resolve("student-fixtures.json");
        JSON.writeValue(manifestFile.toFile(), manifest);
        var seedLog = directory.resolve("seed.log");
        var seed = process(jar, url, secrets, seedLog, "seed", manifestFile.toString()).start();
        assertTrue(seed.waitFor(20, TimeUnit.SECONDS), "Student seed did not finish");
        assertEquals(0, seed.exitValue(), () -> read(seedLog));

        foundation.up();
        assertEquals(issuer, foundation.issuer());
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        origin = URI.create("http://localhost:" + port);
        var appLog = directory.resolve("student.log");
        student = process(jar, url, secrets, appLog, "--server.port=" + port).start();
        var deadline = Instant.now().plusSeconds(25);
        while (student.isAlive() && Instant.now().isBefore(deadline)) {
            try {
                if (get("/api/v1/me", null).statusCode() == 401) {
                    userToken = foundation.studentToken();
                    identityToken = foundation.serviceToken("enrollment", "student.identity.read");
                    eligibilityToken = foundation.serviceToken();
                    cohortToken = foundation.serviceToken("analytics", "student.cohort.read");
                    return;
                }
            } catch (java.io.IOException notListening) {
                Thread.sleep(200);
            }
        }
        throw new AssertionError("Student service did not start: " + read(appLog));
    }

    @AfterAll
    static void stopServices() throws Exception {
        try {
            if (student != null) {
                student.destroy();
                if (!student.waitFor(5, TimeUnit.SECONDS)) {
                    student.destroyForcibly();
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
    void ownProfile() throws Exception {
        var reply = HTTP.send(HttpRequest.newBuilder(origin.resolve("/api/v1/me"))
                        .header("Authorization", "Bearer " + userToken).header("X-Student-Id", INACTIVE_ID).build(),
                HttpResponse.BodyHandlers.ofString());
        var profile = ok(reply);
        assertEquals(STUDENT_ID, profile.required("studentId").asString());
        assertEquals("ACTIVE", profile.required("status").asString());
        assertEquals(6, profile.size());
        assertEquals(400, get("/api/v1/me?studentId=" + INACTIVE_ID, userToken).statusCode());
    }

    @Test
    void wrongRole403() throws Exception {
        assertEquals(403, get("/api/v1/me", foundation.academicAdminToken()).statusCode());
        assertEquals(401, get("/api/v1/me", "invalid-token").statusCode());
        String wrongAudience = foundation.serviceToken("catalog", "billing.fee-policy.read");
        assertEquals(401, get("/api/v1/me", wrongAudience).statusCode());
    }

    @Test
    void unknownMapping404() throws Exception {
        var unmapped = get("/api/v1/me", foundation.studentToken("sdu-test-student-002"));
        assertEquals(404, unmapped.statusCode(), unmapped.body());
        assertEquals("RESOURCE_NOT_FOUND", JSON.readTree(unmapped.body()).required("code").asString());
        assertEquals(404, resolve("unknown-subject", issuer, identityToken).statusCode());
        assertEquals(404, resolve(UUID_SUBJECT, "https://other.example/realms/sdu", identityToken).statusCode());
    }

    @Test
    void eligibilityCoherent() throws Exception {
        var start = Instant.now().minusSeconds(1);
        var result = ok(get("/internal/v1/students/" + INACTIVE_ID + "/eligibility", eligibilityToken));
        assertEquals(INACTIVE_ID, result.required("studentId").asString());
        assertEquals("INACTIVE", result.required("status").asString());
        assertFalse(result.required("eligible").asBoolean());
        assertEquals(1, result.required("statusVersion").asLong());
        var checked = Instant.parse(result.required("checkedAt").asString());
        assertFalse(checked.isBefore(start));
        assertFalse(checked.isAfter(Instant.now().plusSeconds(1)));
    }

    @Test
    void cohortOnlyActive() throws Exception {
        var result = ok(get("/internal/v1/students?status=ACTIVE", cohortToken));
        var ids = result.required("students").valueStream().map(entry -> {
            assertEquals(1, entry.size());
            return entry.required("studentId").asString();
        }).toList();
        assertEquals(107, ids.size());
        assertEquals(ids.size(), result.required("totalStudents").asInt());
        assertEquals(ids.stream().sorted().distinct().toList(), ids);
        assertTrue(ids.contains(STUDENT_ID));
        assertFalse(ids.contains(INACTIVE_ID));
        Instant.parse(result.required("asOf").asString());
        UUID.fromString(result.required("cohortId").asString());
    }

    @Test
    void internalScopeRequired() throws Exception {
        assertEquals(403, resolve(UUID_SUBJECT, issuer, userToken).statusCode());
        assertEquals(403, resolve(UUID_SUBJECT, issuer, eligibilityToken).statusCode());
        assertEquals(403, foundation.status("GET", "/internal/v1/students/by-sub/" + UUID_SUBJECT,
                userToken, null, null));
    }

    @Test
    void subjectHasExactCaseLengthAndEncoding() throws Exception {
        assertEquals(STUDENT_ID, ok(resolve(UUID_SUBJECT, issuer, identityToken)).required("studentId").asString());
        var lowercase = ok(resolve("oidc-subject-42", issuer, identityToken));
        var uppercase = ok(resolve("Oidc-subject-42", issuer, identityToken));
        assertFalse(lowercase.required("studentId").asString().equals(uppercase.required("studentId").asString()));
        assertEquals(404, resolve("OIDC-SUBJECT-42", issuer, identityToken).statusCode());
        for (String subject : List.of("x".repeat(255), RESERVED, "%2F", "/", ".", "..")) {
            assertEquals(subject, ok(resolve(subject, issuer, identityToken)).required("subject").asString());
        }
        for (String invalid : List.of("", "é", "x".repeat(256))) {
            var reply = resolve(invalid, issuer, identityToken);
            assertEquals(400, reply.statusCode(), reply.body());
        }
    }

    private static ProcessBuilder process(Path jar, String url, Path secrets, Path output, String... args) {
        var command = new java.util.ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", jar.toString()));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile());
        var env = process.environment();
        env.put("SDU_STUDENT_JDBC_URL", url);
        env.put("SDU_STUDENT_DB_PASSWORD_FILE", secrets.resolve("student_runtime").toString());
        env.put("SDU_STUDENT_ISSUER", issuer);
        env.put("SDU_STUDENT_JWKS_URI", issuer + "/protocol/openid-connect/certs");
        env.put("SDU_STUDENT_ISSUER_CA", directory.resolve("foundation/tls/issuer-ca.pem").toUri().toString());
        env.put("SDU_STUDENT_SEED_ACTOR_ISSUER", issuer);
        env.put("SDU_STUDENT_SEED_ACTOR_SUBJECT", "integration-fixture");
        return process;
    }

    private static HttpResponse<String> resolve(String subject, String issuer, String token) throws Exception {
        return get("/internal/v1/students/by-sub/" + encode(subject).replace(".", "%2E") + "?issuer=" + encode(issuer),
                token);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static HttpResponse<String> get(String path, String token) throws Exception {
        var request = HttpRequest.newBuilder(origin.resolve(path)).timeout(Duration.ofSeconds(5));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode ok(HttpResponse<String> reply) {
        assertEquals(200, reply.statusCode(), reply.body());
        return JSON.readTree(reply.body());
    }

    @Nested
    class StudentClientIT {
        @Test
        void activeUsesVerifiedStudentIdentity() throws Exception {
            assertEquals("200 " + STUDENT_ID + " 1", probe(origin, userToken, validBody()));
        }

        @Test
        void inactive422() throws Exception {
            var token = foundation.studentToken("sdu-test-student-inactive");
            assertTrue(probe(origin, token, validBody()).startsWith("422 STUDENT_INACTIVE "));
        }

        @Test
        void unknownIdentity404() throws Exception {
            var token = foundation.studentToken("sdu-test-student-002");
            assertTrue(probe(origin, token, validBody()).startsWith("404 RESOURCE_NOT_FOUND "));
        }

        @Test
        void rejectsWrongRoleAndClientProvidedIdentity() throws Exception {
            assertTrue(probe(origin, foundation.academicAdminToken(), validBody()).startsWith("403 FORBIDDEN "));
            String body = """
                    {"sectionId":"%s","studentId":"%s"}
                    """.formatted(UUID.randomUUID(), INACTIVE_ID).strip();
            assertTrue(probe(origin, userToken, body).startsWith("400 INVALID_REQUEST "));
        }

        @Test
        void timeout503NoWrite() throws Exception {
            String database = "jdbc:postgresql://%s:%d/enrollment_db".formatted(postgres.getHost(), postgres.getMappedPort(5432));
            var secrets = directory.resolve("db");
            Flyway.configure().dataSource(database, "enrollment_migration", Files.readString(secrets.resolve("enrollment_migration")))
                    .locations("filesystem:" + ROOT.resolve("services/enrollment/src/main/resources/db/migration")).load().migrate();

            var reachedEligibility = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var proxy = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            proxy.createContext("/internal/v1/students/", exchange -> {
                try (exchange) {
                    if (exchange.getRequestURI().getPath().equals("/internal/v1/students/" + STUDENT_ID + "/eligibility")) {
                        reachedEligibility.countDown();
                        release.await(10, TimeUnit.SECONDS);
                        return;
                    }
                    var request = HttpRequest.newBuilder(origin.resolve(exchange.getRequestURI()))
                            .header("Authorization", exchange.getRequestHeaders().getFirst("Authorization"))
                            .header("X-Correlation-Id", exchange.getRequestHeaders().getFirst("X-Correlation-Id"))
                            .timeout(Duration.ofSeconds(3)).GET().build();
                    var response = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
                    exchange.sendResponseHeaders(response.statusCode(), response.body().length);
                    exchange.getResponseBody().write(response.body());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            proxy.start();
            try {
                var response = probe(URI.create("http://localhost:" + proxy.getAddress().getPort()), userToken, validBody());
                assertEquals(0, reachedEligibility.getCount(), "The eligibility request must reach the fault injector");
                assertTrue(response.startsWith("503 STUDENT_SERVICE_UNAVAILABLE "), response);
                long elapsed = Long.parseLong(response.split(" ")[2]);
                assertTrue(elapsed >= 2_000 && elapsed < 5_000, response);
            } finally {
                release.countDown();
                proxy.stop(0);
            }
            try (var connection = DriverManager.getConnection(database, "enrollment_runtime",
                    Files.readString(secrets.resolve("enrollment_runtime")))) {
                try (var statement = connection.createStatement();
                     var result = statement.executeQuery("""
                             SELECT (SELECT count(*) FROM registrations) + (SELECT count(*) FROM student_term_state)
                                    + (SELECT count(*) FROM seat_ledger) + (SELECT count(*) FROM enrollment_pair_state)
                                    + (SELECT count(*) FROM idempotency_requests) + (SELECT count(*) FROM outbox_events)
                             """)) {
                    assertTrue(result.next());
                    assertEquals(0, result.getLong(1));
                }
            }
        }

        private String validBody() {
            return """
                    {"sectionId":"%s"}
                    """.formatted(UUID.randomUUID()).strip();
        }

        private String probe(URI studentAddress, String token, String body) throws Exception {
            var module = ROOT.resolve("services/enrollment/target");
            var output = Files.createTempFile(directory, "registration-probe-", ".log");
            var launcher = new ProcessBuilder(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Dloader.path=" + module.resolve("test-classes"),
                    "-Dloader.main=vn.sdu.enrollment.security.StudentClientProbe", "-cp",
                    module.resolve("enrollment-service-0.1.0-SNAPSHOT.jar").toString(),
                    "org.springframework.boot.loader.launch.PropertiesLauncher", issuer,
                    directory.resolve("foundation/tls/issuer-ca.pem").toString(), studentAddress.toString(),
                    directory.resolve("foundation/migration/SDU_ENROLLMENT_CLIENT_SECRET").toString(),
                    UUID.randomUUID().toString()).redirectErrorStream(true).redirectOutput(output.toFile());
            launcher.environment().put("SDU_PROBE_USER_TOKEN", token);
            launcher.environment().put("SDU_PROBE_BODY", body);
            var process = launcher.start();
            try {
                assertTrue(process.waitFor(25, TimeUnit.SECONDS), "Enrollment validation probe did not finish");
                assertEquals(0, process.exitValue(), () -> read(output));
                return Files.readAllLines(output).stream().filter(line -> line.startsWith("PROBE_RESULT "))
                        .map(line -> line.substring("PROBE_RESULT ".length())).findFirst()
                        .orElseThrow(() -> new AssertionError(read(output)));
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (java.io.IOException failure) {
            return failure.getClass().getSimpleName();
        }
    }
}
