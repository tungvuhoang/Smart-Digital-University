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
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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

    @Nested
    class RegistrationEndpointIT {
        @Test
        void committedResponseAndMetricsSurviveReplay() throws Exception {
            var secrets = directory.resolve("db");
            try (var database = new PostgreSQLContainer<>(LockedImages.postgres()).withDatabaseName("postgres")
                    .withUsername("sdu_admin").withPassword(UUID.randomUUID().toString())
                    .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/sql/bootstrap.sh"), 0755),
                            "/docker-entrypoint-initdb.d/10-sdu-bootstrap.sh")
                    .withCopyFileToContainer(MountableFile.forHostPath(secrets), "/run/secrets/sdu-db")
                    .withEnv("SDU_DB_PASSWORD_DIR", "/run/secrets/sdu-db")) {
                database.start();
                String url = "jdbc:postgresql://%s:%d/enrollment_db".formatted(database.getHost(), database.getMappedPort(5432));
                var migrationSecret = Files.readString(secrets.resolve("enrollment_migration"));
                Flyway.configure().dataSource(url, "enrollment_migration", migrationSecret)
                        .locations("filesystem:" + ROOT.resolve("services/enrollment/src/main/resources/db/migration")).load().migrate();

                var offline = new AtomicBoolean();
                var calls = new AtomicInteger();
                var delayedEligibility = new AtomicReference<CountDownLatch>();
                Set<String> eligibilityTokens = ConcurrentHashMap.newKeySet();
                var proxy = studentProxy(offline, calls, delayedEligibility, eligibilityTokens);
                proxy.start();
                int port;
                try (var available = new ServerSocket(0)) {
                    port = available.getLocalPort();
                }
                var enrollmentAddress = URI.create("http://127.0.0.1:" + port);
                var log = directory.resolve("registration-endpoint.log");
                Process app = null;
                try (var db = DriverManager.getConnection(url, "enrollment_runtime",
                        Files.readString(secrets.resolve("enrollment_runtime")));
                     var owner = DriverManager.getConnection(url, "enrollment_migration", migrationSecret)) {
                    UUID section = seedOpenSection(db);
                    app = launchEnrollment(port, url, secrets, proxy.getAddress().getPort(), log);
                    awaitEnrollment(enrollmentAddress, app, log);
                    var key = UUID.randomUUID().toString();
                    var correlation = UUID.randomUUID();
                    var accepted = register(enrollmentAddress, section, key, correlation);
                    var original = okStatus(accepted, 201);
                    var registration = UUID.fromString(original.required("registrationId").asString());
                    assertEquals(STUDENT_ID, original.required("studentId").asString());
                    assertEquals(1, number(db, "SELECT count(*) FROM audit_records WHERE correlation_id=? AND outcome='SUCCESS'",
                            correlation));
                    assertEquals(1, number(db, "SELECT count(*) FROM outbox_events WHERE aggregate_id=?", registration));

                    var rejectedTrace = UUID.randomUUID();
                    var duplicate = register(enrollmentAddress, section, UUID.randomUUID().toString(), rejectedTrace);
                    assertEquals("ALREADY_ENROLLED", okStatus(duplicate, 409).required("code").asString());
                    assertEquals(1, number(db, "SELECT count(*) FROM audit_records WHERE correlation_id=? AND outcome='REJECTED'",
                            rejectedTrace));
                    assertEquals(1, metric(enrollmentAddress, "accepted", ""));
                    assertEquals(1, metric(enrollmentAddress, "rejected", "?tag=code:ALREADY_ENROLLED"));
                    verifyRegistrationReads(enrollmentAddress, section, registration, original.required("termId").asString());

                    db.setAutoCommit(false);
                    sql(db, """
                            UPDATE registrations SET status='CANCELLED',version=2,cancelled_at=clock_timestamp(),
                                enrollment_pair_version=2 WHERE registration_id=?
                            """, registration);
                    sql(db, "UPDATE enrollment_pair_state SET pair_version=2,desired_status='UNENROLLED' WHERE section_id=?", section);
                    sql(db, "UPDATE seat_ledger SET used_seats=0 WHERE section_id=?", section);
                    sql(db, "UPDATE student_term_state SET credits=0 WHERE student_id=?", UUID.fromString(STUDENT_ID));
                    db.commit();
                    db.setAutoCommit(true);

                    var timeoutKey = UUID.randomUUID().toString();
                    var timeoutTrace = UUID.randomUUID();
                    var releaseEligibility = new CountDownLatch(1);
                    int beforeTimeout = calls.get();
                    delayedEligibility.set(releaseEligibility);
                    try {
                        long started = System.nanoTime();
                        var timeout = register(enrollmentAddress, section, timeoutKey, timeoutTrace);
                        assertEquals("STUDENT_SERVICE_UNAVAILABLE", okStatus(timeout, 503).required("code").asString());
                        var elapsed = Duration.ofNanos(System.nanoTime() - started);
                        assertTrue(elapsed.compareTo(Duration.ofSeconds(2)) >= 0
                                && elapsed.compareTo(Duration.ofSeconds(5)) < 0, elapsed::toString);
                        assertEquals(beforeTimeout + 2, calls.get(), "Identity and the delayed eligibility request reached Student");
                    } finally {
                        delayedEligibility.set(null);
                        releaseEligibility.countDown();
                    }
                    assertEquals(0, number(db, "SELECT count(*) FROM idempotency_requests WHERE idempotency_key=?", timeoutKey));
                    assertEquals(0, number(db, "SELECT count(*) FROM outbox_events WHERE correlation_id=?", timeoutTrace));
                    assertEquals(0, number(db, "SELECT used_seats FROM seat_ledger WHERE section_id=?", section));
                    assertEquals(0, number(db, """
                            SELECT s.credits FROM student_term_state s JOIN catalog_projection p USING (term_id) WHERE p.section_id=?
                            """, section));
                    assertEquals(1, number(db, "SELECT count(*) FROM registrations WHERE section_id=? AND status='CANCELLED'", section));
                    assertEquals(0, number(db, "SELECT count(*) FROM registrations WHERE section_id=? AND status='ACTIVE'", section));
                    assertEquals(1, number(db, """
                            SELECT count(*) FROM enrollment_pair_state WHERE section_id=? AND pair_version=2
                                AND desired_status='UNENROLLED'
                            """, section));
                    assertEquals(1, eligibilityTokens.size(), "Successful, duplicate and delayed preflight share a scoped credential");

                    try (var statement = owner.createStatement()) {
                        statement.execute("""
                                CREATE FUNCTION fail_registration_commit() RETURNS trigger LANGUAGE plpgsql AS $$
                                BEGIN RAISE EXCEPTION 'injected deferred registration failure' USING ERRCODE='23514'; END $$;
                                CREATE CONSTRAINT TRIGGER fail_registration_commit AFTER INSERT ON outbox_events
                                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION fail_registration_commit();
                                """);
                    }
                    var failedKey = UUID.randomUUID().toString();
                    var failedTrace = UUID.randomUUID();
                    assertEquals("DEPENDENCY_UNAVAILABLE", okStatus(register(enrollmentAddress, section, failedKey, failedTrace), 503)
                            .required("code").asString());
                    assertEquals(0, number(db, "SELECT count(*) FROM idempotency_requests WHERE idempotency_key=?", failedKey));
                    assertEquals(0, number(db, "SELECT count(*) FROM outbox_events WHERE correlation_id=?", failedTrace));
                    assertEquals(0, number(db, "SELECT count(*) FROM audit_records WHERE correlation_id=? AND outcome='SUCCESS'", failedTrace));
                    assertEquals(0, number(db, "SELECT used_seats FROM seat_ledger WHERE section_id=?", section));

                    offline.set(true);
                    int callsBeforeReplay = calls.get();
                    var replay = register(enrollmentAddress, section, key, UUID.randomUUID());
                    assertEquals(original, okStatus(replay, 201));
                    assertEquals(accepted.headers().firstValue("Content-Type"), replay.headers().firstValue("Content-Type"));
                    assertEquals(callsBeforeReplay, calls.get());
                    assertEquals(1, metric(enrollmentAddress, "accepted", ""));
                    assertEquals(1, number(db, "SELECT count(*) FROM registrations WHERE section_id=?", section));
                    assertEquals(1, number(db, "SELECT count(*) FROM idempotency_requests WHERE resource_id=?", registration));
                    try (var statement = owner.createStatement()) {
                        statement.execute("DROP TRIGGER fail_registration_commit ON outbox_events");
                    }
                    offline.set(false);
                    inactiveOwner(enrollmentAddress, db, seedOpenSection(db));
                } finally {
                    proxy.stop(0);
                    if (app != null) {
                        app.destroy();
                        if (!app.waitFor(5, TimeUnit.SECONDS)) app.destroyForcibly();
                    }
                }
            }
        }

        private void inactiveOwner(URI address, Connection db, UUID section) throws Exception {
            var id = UUID.randomUUID();
            var inactive = UUID.fromString(INACTIVE_ID);
            // Retain a valid historical registration made while the currently INACTIVE student was ACTIVE.
            db.setAutoCommit(false);
            sql(db, """
                    INSERT INTO student_term_state(student_id,term_id,credits)
                    SELECT ?,term_id,credits FROM catalog_projection WHERE section_id=?
                    """, inactive, section);
            sql(db, """
                    INSERT INTO enrollment_pair_state(student_id,section_id,pair_version,desired_status,latest_registration_id)
                    VALUES (?,?,1,'ENROLLED',?)
                    """, inactive, section, id);
            sql(db, """
                    INSERT INTO registrations(registration_id,student_id,term_id,section_id,course_id,course_code,credits,
                        status,version,enrollment_pair_version,student_status_version,eligibility_checked_at,registered_at)
                    SELECT ?,?,p.term_id,p.section_id,p.course_id,p.course_code,p.credits,
                        'ACTIVE',1,1,1,t.opened_at,t.opened_at
                    FROM catalog_projection p JOIN enrollment_terms t ON p.term_id=t.term_id WHERE p.section_id=?
                    """, id, inactive, section);
            sql(db, "UPDATE seat_ledger SET used_seats=1 WHERE section_id=?", section);
            db.commit();
            db.setAutoCommit(true);

            var wrongOwner = cancel(address, id, userToken, UUID.randomUUID());
            assertEquals("RESOURCE_NOT_FOUND", okStatus(wrongOwner, 404).required("code").asString());
            var token = foundation.studentToken("sdu-test-student-inactive");
            assertEquals("INACTIVE", ok(get("/internal/v1/students/" + INACTIVE_ID + "/eligibility",
                    eligibilityToken)).required("status").asString());
            var trace = UUID.randomUUID();
            var cancelled = cancel(address, id, token, trace);
            assertEquals(204, cancelled.statusCode(), cancelled.body());
            assertEquals("", cancelled.body());
            assertEquals(trace.toString(), cancelled.headers().firstValue("X-Correlation-Id").orElseThrow());
            assertEquals(204, cancel(address, id, token, UUID.randomUUID()).statusCode());
            assertEquals(1, number(db, "SELECT count(*) FROM registrations WHERE registration_id=? AND status='CANCELLED'", id));
            verifyOwnershipTimestamp(address, db, id, "CANCELLED", 2, "cancelled_at");
            assertEquals(0, number(db, "SELECT used_seats FROM seat_ledger WHERE section_id=?", section));
            assertEquals(1, number(db, """
                    SELECT count(*) FROM audit_records WHERE resource_id=? AND action='REGISTRATION_CANCEL'
                        AND outcome='SUCCESS' AND actor_subject='11000000-0000-4000-8000-000000001101'
                    """, id));
        }

        private HttpResponse<String> cancel(URI address, UUID id, String token, UUID correlation) throws Exception {
            var request = HttpRequest.newBuilder(address.resolve("/api/v1/registrations/" + id))
                    .timeout(Duration.ofSeconds(8)).header("Authorization", "Bearer " + token)
                    .header("X-Correlation-Id", correlation.toString()).header("X-Student-Id", INACTIVE_ID)
                    .DELETE().build();
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        }

        private HttpServer studentProxy(AtomicBoolean offline, AtomicInteger calls,
                                        AtomicReference<CountDownLatch> delayedEligibility,
                                        Set<String> eligibilityTokens) throws Exception {
            var server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/internal/v1/students/", exchange -> {
                calls.incrementAndGet();
                try (exchange) {
                    if (offline.get()) {
                        exchange.sendResponseHeaders(503, -1);
                        return;
                    }
                    if (exchange.getRequestURI().getPath().endsWith("/eligibility")) {
                        eligibilityTokens.add(exchange.getRequestHeaders().getFirst("Authorization"));
                        var release = delayedEligibility.get();
                        if (release != null) {
                            release.await(10, TimeUnit.SECONDS);
                            return;
                        }
                    }
                    var request = HttpRequest.newBuilder(origin.resolve(exchange.getRequestURI()))
                            .header("Authorization", exchange.getRequestHeaders().getFirst("Authorization"))
                            .header("X-Correlation-Id", exchange.getRequestHeaders().getFirst("X-Correlation-Id"))
                            .timeout(Duration.ofSeconds(3)).GET().build();
                    var result = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(result.statusCode(), result.body().length);
                    exchange.getResponseBody().write(result.body());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            return server;
        }

        private Process launchEnrollment(int port, String database, Path secrets, int studentPort, Path log) throws Exception {
            var target = ROOT.resolve("services/enrollment/target");
            var launch = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Dloader.path=" + target.resolve("test-classes"),
                    "-Dloader.main=vn.sdu.fixtures.RegistrationProbeApplication", "-cp",
                    target.resolve("enrollment-service-0.1.0-SNAPSHOT.jar").toString(),
                    "org.springframework.boot.loader.launch.PropertiesLauncher", "--server.port=" + port,
                    "--server.address=127.0.0.1", "--management.endpoints.web.exposure.include=health,metrics")
                    .redirectErrorStream(true).redirectOutput(log.toFile());
            var env = launch.environment();
            env.put("SDU_ENROLLMENT_JDBC_URL", database);
            env.put("SDU_ENROLLMENT_DB_PASSWORD_FILE", secrets.resolve("enrollment_runtime").toString());
            env.put("SDU_ENROLLMENT_ISSUER", issuer);
            env.put("SDU_ENROLLMENT_JWKS_URI", issuer + "/protocol/openid-connect/certs");
            env.put("SDU_ENROLLMENT_ISSUER_CA", directory.resolve("foundation/tls/issuer-ca.pem").toUri().toString());
            env.put("SDU_ENROLLMENT_STUDENT_BASE_URL", "http://localhost:" + studentPort);
            env.put("SDU_ENROLLMENT_CLIENT_SECRET_FILE",
                    directory.resolve("foundation/migration/SDU_ENROLLMENT_CLIENT_SECRET").toString());
            return launch.start();
        }

        private void awaitEnrollment(URI address, Process app, Path log) throws Exception {
            var limit = Instant.now().plusSeconds(30);
            while (app.isAlive() && Instant.now().isBefore(limit)) {
                try {
                    var request = HttpRequest.newBuilder(address.resolve("/actuator/health/liveness")).GET().build();
                    if (HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) return;
                } catch (java.io.IOException notReady) {
                    Thread.sleep(150);
                }
            }
            throw new AssertionError(read(log));
        }

        private HttpResponse<String> register(URI address, UUID section, String key, UUID correlation) throws Exception {
            var request = HttpRequest.newBuilder(address.resolve("/api/v1/registrations")).timeout(Duration.ofSeconds(8))
                    .header("Authorization", "Bearer " + userToken).header("Content-Type", "application/json")
                    .header("Idempotency-Key", key).header("X-Correlation-Id", correlation.toString())
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.createObjectNode().put("sectionId", section.toString()).toString()));
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        private void verifyRegistrationReads(URI address, UUID section, UUID registration, String term) throws Exception {
            var availability = "/api/v1/sections/" + section + "/availability";
            for (var token : List.of(userToken, foundation.academicAdminToken())) {
                var result = okStatus(enrollmentRead(address, availability, token), 200);
                assertEquals(1, result.required("usedSeats").asInt());
                assertEquals(1, result.required("availableSeats").asInt());
                assertEquals("OPEN", result.required("registrationStatus").asString());
                Instant.parse(result.required("asOf").asString());
            }
            assertEquals(403, enrollmentRead(address, availability, foundation.financeAdminToken()).statusCode());

            String list = "/api/v1/registrations/me?termId=" + term + "&status=ACTIVE&size=1";
            var owned = okStatus(enrollmentRead(address, list, userToken), 200);
            assertEquals(1, owned.required("totalElements").asInt());
            var item = owned.required("items").required(0);
            assertEquals(registration.toString(), item.required("registrationId").asString());
            assertFalse(item.has("studentId"));
            assertTrue(item.required("cancelledAt").isNull());
            var other = foundation.studentToken("sdu-test-student-003");
            var foreign = okStatus(enrollmentRead(address, list, other), 200);
            assertEquals(0, foreign.required("totalElements").asInt());
            assertTrue(foreign.required("items").isEmpty());
            var unmapped = foundation.studentToken("sdu-test-student-002");
            assertEquals("RESOURCE_NOT_FOUND", okStatus(enrollmentRead(address, list, unmapped), 404)
                    .required("code").asString());
            assertEquals("INVALID_REQUEST", okStatus(enrollmentRead(address,
                    "/api/v1/registrations/me?size=101", userToken), 400).required("code").asString());

            var ownership = "/internal/v1/registrations/" + registration + "/ownership";
            var integration = foundation.serviceToken("integration", "enrollment.ownership.read");
            var currentOwnership = okStatus(enrollmentRead(address, ownership, integration), 200);
            assertEquals(STUDENT_ID, currentOwnership.required("studentId").asString());
            assertEquals("ACTIVE", currentOwnership.required("status").asString());
            assertEquals(item.required("enrollmentPairVersion"), currentOwnership.required("enrollmentPairVersion"));
            assertEquals(item.required("registeredAt"), currentOwnership.required("updatedAt"));
            assertEquals(403, enrollmentRead(address, ownership, other).statusCode());
            var wrongScope = foundation.serviceToken("billing", "enrollment.term.read");
            assertEquals(403, enrollmentRead(address, ownership, wrongScope).statusCode());
            var anonymous = HttpRequest.newBuilder(address.resolve(ownership)).GET().build();
            assertEquals(401, HTTP.send(anonymous, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(404, enrollmentRead(address, "/internal/v1/registrations/" + UUID.randomUUID()
                    + "/ownership", integration).statusCode());
        }

        private void verifyOwnershipTimestamp(URI address, Connection db, UUID id,
                                              String status, int version, String timestampColumn) throws Exception {
            var integration = foundation.serviceToken("integration", "enrollment.ownership.read");
            var response = okStatus(enrollmentRead(address,
                    "/internal/v1/registrations/" + id + "/ownership", integration), 200);
            assertEquals(status, response.required("status").asString());
            assertEquals(version, response.required("enrollmentPairVersion").asInt());
            try (var query = db.prepareStatement("""
                    SELECT registered_at,cancelled_at FROM registrations WHERE registration_id=?
                    """)) {
                query.setObject(1, id);
                try (var rows = query.executeQuery()) {
                    assertTrue(rows.next());
                    assertEquals(rows.getObject(timestampColumn, OffsetDateTime.class).toInstant().toString(),
                            response.required("updatedAt").asString());
                }
            }
        }

        private HttpResponse<String> enrollmentRead(URI address, String path, String token) throws Exception {
            var request = HttpRequest.newBuilder(address.resolve(path)).timeout(Duration.ofSeconds(8))
                    .header("Authorization", "Bearer " + token).header("X-Student-Id", STUDENT_ID).GET().build();
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        }

        private double metric(URI address, String metric, String query) throws Exception {
            var request = HttpRequest.newBuilder(address.resolve("/actuator/metrics/sdu.enrollment.registration." + metric + query))
                    .timeout(Duration.ofSeconds(4)).GET().build();
            return ok(HTTP.send(request, HttpResponse.BodyHandlers.ofString())).required("measurements").required(0)
                    .required("value").asDouble();
        }

        private JsonNode okStatus(HttpResponse<String> result, int status) {
            assertEquals(status, result.statusCode(), result.body());
            return JSON.readTree(result.body());
        }

        static UUID seedOpenSection(Connection db) throws Exception {
            UUID term = UUID.randomUUID(), section = UUID.randomUUID(), course = UUID.randomUUID();
            var now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).atOffset(ZoneOffset.UTC);
            var open = now.minusMinutes(1);
            var close = now.plusMinutes(10);
            var due = close.plusHours(2);
            String snapshot = hash(Map.of("sectionId", section, "termId", term, "courseId", course, "sectionCode", "REG-01",
                    "courseCode", "REG", "courseName", "Registration fixture", "credits", 3, "capacity", 2,
                    "snapshotVersion", 1, "scheduleSlots", List.of(Map.of("dayOfWeek", 2,
                            "startTime", "07:00:00", "endTime", "09:00:00"))));
            String manifest = hash(Map.of("termId", term, "manifestVersion", 1, "registrationOpenAt", open.toInstant().toString(),
                    "registrationCloseAt", close.toInstant().toString(), "paymentDueAt", due.toInstant().toString(),
                    "expectedSections", List.of(Map.of("sectionId", section, "snapshotVersion", 1, "snapshotHash", snapshot))));
            db.setAutoCommit(false);
            sql(db, """
                    INSERT INTO enrollment_terms (term_id,lifecycle_status,lifecycle_version,manifest_version,manifest_hash,
                        registration_open_at,registration_close_at,payment_due_at,fee_policy_id,unit_price_vnd,expected_section_count)
                    VALUES (?,'PREPARING',1,1,?,?,?,?,?,450000,1)
                    """, term, manifest, open, close, due, UUID.randomUUID());
            sql(db, """
                    INSERT INTO catalog_projection (section_id,term_id,course_id,section_code,course_code,course_name,
                        credits,capacity,snapshot_version,snapshot_hash,published_at)
                    VALUES (?,?,?,'REG-01','REG','Registration fixture',3,2,1,?,?)
                    """, section, term, course, snapshot, open.minusMinutes(1));
            sql(db, "INSERT INTO catalog_schedule_projection VALUES (?,0,2,time '07:00',time '09:00')", section);
            sql(db, "INSERT INTO seat_ledger(section_id,capacity,used_seats) VALUES (?,2,0)", section);
            sql(db, "INSERT INTO term_manifest_sections VALUES (?,?,1,?)", term, section, snapshot);
            sql(db, "UPDATE enrollment_terms SET lifecycle_status='READY',lifecycle_version=2,ready_at=? WHERE term_id=?", open, term);
            sql(db, "UPDATE enrollment_terms SET lifecycle_status='OPEN',lifecycle_version=3,opened_at=? WHERE term_id=?", now, term);
            db.commit();
            db.setAutoCommit(true);
            return section;
        }

        private static String hash(Map<?, ?> data) throws Exception {
            var canonical = new org.erdtman.jcs.JsonCanonicalizer(JSON.writeValueAsString(data)).getEncodedUTF8();
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(canonical));
        }

        private static void sql(Connection db, String query, Object... parameters) throws Exception {
            try (var statement = db.prepareStatement(query)) {
                for (int index = 0; index < parameters.length; index++) statement.setObject(index + 1, parameters[index]);
                assertEquals(1, statement.executeUpdate());
            }
        }

        private int number(Connection db, String query, Object parameter) throws Exception {
            try (var statement = db.prepareStatement(query)) {
                statement.setObject(1, parameter);
                try (var result = statement.executeQuery()) {
                    assertTrue(result.next());
                    return result.getInt(1);
                }
            }
        }
    }
}
