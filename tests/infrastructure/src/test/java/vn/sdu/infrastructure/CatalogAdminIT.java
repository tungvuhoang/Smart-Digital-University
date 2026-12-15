package vn.sdu.infrastructure;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import org.erdtman.jcs.JsonCanonicalizer;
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
    void academicCourseDiscoveryExposesCurrentVersionForConditionalEdit() throws Exception {
        var created = result(post(COURSES, UUID.randomUUID(), course(UUID.randomUUID().toString(), 3)), 201, 1);
        String id = created.required("courseId").asString();
        var listing = send("GET", COURSES + "?page=0&size=100", admin, null, null, null);
        assertEquals(200, listing.statusCode(), listing.body());
        var items = JSON.readTree(listing.body()).required("items");
        var selected = java.util.stream.IntStream.range(0, items.size()).mapToObj(items::get)
                .filter(item -> id.equals(item.required("courseId").asString())).findFirst().orElseThrow();
        assertEquals(1, selected.required("version").asLong());
        assertError(send("GET", COURSES, foundation.studentToken(), null, null, null), 403, "FORBIDDEN");
        result(send("PATCH", COURSES + "/" + id, admin, "\"1\"", UUID.randomUUID(),
                "{\"name\":\"Updated from list\"}"), 200, 2);
        assertError(send("PATCH", COURSES + "/" + id, admin, "\"1\"", UUID.randomUUID(),
                "{\"name\":\"Stale\"}"), 412, "VERSION_MISMATCH");
    }

    @Test
    void financeTermOptionsIncludeDraftsButSystemOptionsDoNot() throws Exception {
        var created = result(post(TERMS, UUID.randomUUID(), term(UUID.randomUUID().toString())), 201, 1);
        String id = created.required("termId").asString();
        var finance = send("GET", "/api/v1/admin/term-options?page=0&size=100",
                foundation.financeAdminToken(), null, null, null);
        assertEquals(200, finance.statusCode(), finance.body());
        var items = JSON.readTree(finance.body()).required("items");
        var selected = java.util.stream.IntStream.range(0, items.size()).mapToObj(items::get)
                .filter(item -> id.equals(item.required("termId").asString())).findFirst().orElseThrow();
        assertEquals(created.required("code").asString(), selected.required("code").asString());
        assertEquals(created.required("name").asString(), selected.required("name").asString());
        var system = send("GET", "/api/v1/admin/term-options?page=0&size=100",
                foundation.systemAdminToken(), null, null, null);
        assertEquals(200, system.statusCode(), system.body());
        assertEquals(0, JSON.readTree(system.body()).required("totalElements").asInt());
        assertError(send("GET", "/api/v1/admin/term-options", foundation.studentToken(), null, null, null),
                403, "FORBIDDEN");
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

    @Nested
    class SectionIT {
        private static final String SECTIONS = "/api/v1/admin/sections";
        private static final String FIRST = """
                {"dayOfWeek":2,"startTime":"08:00:00","endTime":"09:00:00"}
                """;
        private static final String ADJACENT = """
                {"dayOfWeek":2,"startTime":"09:00:00","endTime":"10:00:00"}
                """;

        @Test
        void validMultiSlot() throws Exception {
            var parent = parent();
            var trace = UUID.randomUUID();
            var created = result(post(SECTIONS, trace, section(parent, 10, ADJACENT + "," + FIRST)), 201, 1);
            var id = UUID.fromString(created.required("sectionId").asString());
            assertEquals("DRAFT", created.required("status").asString());
            assertEquals(parent.term(), created.required("termId").asString());
            assertEquals("08:00:00", created.required("scheduleSlots").required(0).required("startTime").asString());
            assertEquals(2, count("SELECT count(*) FROM section_schedule_slots WHERE section_id = ?", id));
            assertAudit(trace, id, "SECTION_CREATE", "SUCCESS", null);
            var update = UUID.randomUUID();
            var patched = result(send("PATCH", SECTIONS + "/" + id, admin, "\"1\"", update,
                    "{\"capacity\":12,\"scheduleSlots\":[" + ADJACENT + "]}"), 200, 2);
            assertEquals(12, patched.required("capacity").asInt());
            assertEquals(1, patched.required("scheduleSlots").size());
            assertEquals(1, count("SELECT count(*) FROM section_schedule_slots WHERE section_id = ?", id));
            assertAudit(update, id, "SECTION_UPDATE", "SUCCESS", null);
        }

        @Test
        void adjacentSlots() throws Exception {
            result(post(SECTIONS, UUID.randomUUID(), section(parent(), 1, FIRST + "," + ADJACENT)), 201, 1);
        }

        @Test
        void rejectInternalOverlap() throws Exception {
            var parent = parent();
            for (var bad : List.of(FIRST, FIRST.replace("08:00:00", "08:59:00"),
                    FIRST.replace("08:00:00", "23:00:00"))) {
                var trace = UUID.randomUUID();
                assertError(post(SECTIONS, trace, section(parent, 10, FIRST + "," + bad)),
                        422, "INVALID_BUSINESS_CONFIGURATION");
                assertAudit(trace, null, "SECTION_CREATE", "REJECTED", "INVALID_BUSINESS_CONFIGURATION");
            }
        }

        @Test
        void rejectInvalidCapacity() throws Exception {
            var parent = parent();
            for (int capacity : List.of(0, 1001)) {
                assertError(post(SECTIONS, UUID.randomUUID(), section(parent, capacity, FIRST)),
                        422, "INVALID_BUSINESS_CONFIGURATION");
            }
            assertError(post(SECTIONS, UUID.randomUUID(), section(parent, 10, FIRST).replace("\"credits\":3", "\"credits\":7")),
                    422, "INVALID_BUSINESS_CONFIGURATION");
        }

        @Test
        void termImmutable() throws Exception {
            var parent = parent();
            var created = result(post(SECTIONS, UUID.randomUUID(), section(parent, 10, FIRST)), 201, 1);
            var id = UUID.fromString(created.required("sectionId").asString());
            assertError(send("PATCH", SECTIONS + "/" + id, admin, "\"1\"", UUID.randomUUID(),
                    "{\"termId\":\"" + UUID.randomUUID() + "\"}"), 400, "INVALID_REQUEST");
            try (var db = connection(); var query = db.prepareStatement("""
                    UPDATE terms SET preparation_status = 'PREPARING', manifest_version = 1,
                        manifest_hash = repeat('a', 64), manifest_payload = '{}'::jsonb WHERE term_id = ?
                    """)) {
                query.setObject(1, UUID.fromString(parent.term()));
                assertEquals(1, query.executeUpdate());
            }
            assertError(send("PATCH", SECTIONS + "/" + id, admin, "\"1\"", UUID.randomUUID(),
                    "{\"capacity\":11}"), 409, "IMMUTABLE_RESOURCE");
            assertError(post(SECTIONS, UUID.randomUUID(), section(parent, 10, FIRST)), 409, "IMMUTABLE_RESOURCE");
        }

        @Test
        void auditFailureRollsBackSectionAndSlots() throws Exception {
            var parent = parent();
            var trace = UUID.randomUUID();
            try (var db = connection(); var sql = db.createStatement()) {
                sql.execute("ALTER TABLE audit_records ADD CONSTRAINT section_test_audit_failure CHECK (correlation_id <> '"
                        + trace + "')");
            }
            assertError(post(SECTIONS, trace, section(parent, 10, FIRST)), 500, "INTERNAL_ERROR");
            assertEquals(0, count("SELECT count(*) FROM sections WHERE term_id = ?", UUID.fromString(parent.term())));
            var created = result(post(SECTIONS, UUID.randomUUID(), section(parent, 10, FIRST)), 201, 1);
            var id = UUID.fromString(created.required("sectionId").asString());
            assertError(send("PATCH", SECTIONS + "/" + id, admin, "\"1\"", trace,
                    "{\"capacity\":12,\"scheduleSlots\":[" + ADJACENT + "]}"), 500, "INTERNAL_ERROR");
            assertEquals(1, count("SELECT count(*) FROM sections WHERE section_id = ? AND version = 1 AND capacity = 10", id));
            assertEquals(1, count("SELECT count(*) FROM section_schedule_slots WHERE section_id = ?", id));
            assertEquals(1, count("SELECT count(*) FROM section_schedule_slots WHERE section_id = ? AND start_time = TIME '08:00:00'", id));
            assertEquals(0, count("SELECT count(*) FROM audit_records WHERE correlation_id = ?", trace));
        }

        private Parent parent() throws Exception {
            var term = result(post(TERMS, UUID.randomUUID(), term(UUID.randomUUID().toString())), 201, 1);
            var course = result(post(COURSES, UUID.randomUUID(), course(UUID.randomUUID().toString(), 3)), 201, 1);
            return new Parent(term.required("termId").asString(), course.required("courseId").asString());
        }

        private String section(Parent parent, int capacity, String slots) {
            return """
                    {"termId":"%s","courseId":"%s","sectionCode":"%s","credits":3,"capacity":%d,"scheduleSlots":[%s]}
                    """.formatted(parent.term(), parent.course(), UUID.randomUUID(), capacity, slots);
        }

        private record Parent(String term, String course) {}
    }

    @Nested
    class SectionPublishIT {
        private static final String SECTIONS = "/api/v1/admin/sections";

        @Test
        void oneEventOnRepeatedPublish() throws Exception {
            var draft = draft();
            var trace = UUID.randomUUID();
            var first = result(publish(draft, trace), 200, 2);
            assertEquals("PUBLISHED", first.required("status").asString());
            var event = outbox(draft.section());
            var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                    .getSchema(Files.readString(ROOT.resolve("contracts/json-schema/section-published-v1.json")),
                            InputFormat.JSON);
            var violations = schema.validate(event.body(), InputFormat.JSON,
                    context -> context.executionConfig(config -> config.formatAssertionsEnabled(true)));
            assertTrue(violations.isEmpty(), violations::toString);
            var envelope = JSON.readTree(event.body());
            var data = envelope.required("data");
            assertEquals("SectionPublished.v1", envelope.required("eventType").asString());
            assertEquals("catalog-service", envelope.required("producer").asString());
            assertEquals("Section", envelope.required("aggregateType").asString());
            assertTrue(envelope.required("causationId").isNull());
            assertEquals(draft.section().toString(), envelope.required("aggregateId").asString());
            assertEquals(event.id().toString(), envelope.required("eventId").asString());
            assertEquals(trace.toString(), envelope.required("correlationId").asString());
            assertEquals(2L, envelope.required("aggregateVersion").asLong());
            assertEquals(2L, data.required("snapshotVersion").asLong());
            assertEquals(first.required("courseName"), data.required("courseName"));
            assertEquals(first.required("scheduleSlots"), data.required("scheduleSlots"));
            assertEquals("08:00:00", data.required("scheduleSlots").required(0).required("startTime").asString());
            assertEquals(envelope.required("occurredAt"), data.required("publishedAt"));
            var input = ((tools.jackson.databind.node.ObjectNode) data).deepCopy();
            String snapshotHash = input.remove("snapshotHash").asString();
            input.remove("publishedAt");
            assertEquals(hash(input), snapshotHash);
            assertEquals(hash(envelope), event.hash());
            assertEquals("university.catalog.section-published.v1", event.routingKey());
            assertEquals("PENDING", event.status());
            assertEquals(1, count("""
                    SELECT count(*) FROM sections s JOIN outbox_events e ON e.aggregate_id = s.section_id
                    WHERE s.section_id = ? AND s.snapshot_hash = e.payload->'data'->>'snapshotHash'
                        AND s.published_at = e.occurred_at AND s.version = e.aggregate_version
                    """, draft.section()));
            assertAudit(trace, draft.section(), "SECTION_PUBLISH", "SUCCESS", null);
            String stored = sectionRow(draft.section());
            assertRepeat(draft, first);
            lockManifest(draft.term());
            assertRepeat(draft, first);
            assertEquals(stored, sectionRow(draft.section()));
            assertEquals(event, outbox(draft.section()));
            assertEquals(1, count("""
                    SELECT count(*) FROM audit_records WHERE resource_id = ? AND action = 'SECTION_PUBLISH'
                    """, draft.section()));
            assertError(send("POST", publishPath(draft), null, null, UUID.randomUUID(), "{}"),
                    401, "UNAUTHENTICATED");
            assertError(send("POST", publishPath(draft), foundation.studentToken(), null, UUID.randomUUID(), "{}"),
                    403, "FORBIDDEN");
            assertError(post(publishPath(draft), UUID.randomUUID(), "{\"extra\":true}"), 400, "INVALID_REQUEST");
        }

        @Test
        void draftInLockedTermRejected() throws Exception {
            var draft = draft();
            // Defensive fixture for the impossible-through-normal-workflow DRAFT/locked combination.
            lockManifest(draft.term());
            var trace = UUID.randomUUID();
            assertError(publish(draft, trace), 409, "IMMUTABLE_RESOURCE");
            assertDraft(draft);
            assertAudit(trace, draft.section(), "SECTION_PUBLISH", "REJECTED", "IMMUTABLE_RESOURCE");
        }

        @Test
        void publishedImmutable() throws Exception {
            var draft = draft();
            var published = result(publish(draft, UUID.randomUUID()), 200, 2);
            for (String body : List.of("{\"capacity\":11}", "{\"sectionCode\":\"new-code\"}",
                    "{\"scheduleSlots\":[{\"dayOfWeek\":1,\"startTime\":\"07:00:00\",\"endTime\":\"08:00:00\"}]}")) {
                assertError(send("PATCH", SECTIONS + "/" + draft.section(), admin, "\"2\"", UUID.randomUUID(), body),
                        409, "IMMUTABLE_RESOURCE");
            }
            String course = COURSES + "/" + draft.course();
            assertError(send("PATCH", course, admin, "\"1\"", UUID.randomUUID(), "{\"code\":\"new-code\"}"),
                    409, "IMMUTABLE_RESOURCE");
            result(send("PATCH", course, admin, "\"1\"", UUID.randomUUID(), "{\"name\":\"Renamed\"}"), 200, 2);
            assertRepeat(draft, published);
        }

        @Test
        void courseCodeRace() throws Exception {
            var draft = draft();
            var trace = UUID.randomUUID();
            try (var executor = Executors.newSingleThreadExecutor(); var writer = connection();
                 var lockObserver = connection()) {
                writer.setAutoCommit(false);
                try (var update = writer.prepareStatement("UPDATE courses SET code = 'RACE-WINNER' WHERE course_id = ?")) {
                    update.setObject(1, draft.course());
                    assertEquals(1, update.executeUpdate());
                }
                String transactionId;
                try (var sql = writer.createStatement(); var rows = sql.executeQuery("SELECT pg_current_xact_id()::text")) {
                    assertTrue(rows.next());
                    transactionId = rows.getString(1);
                }
                var publishing = executor.submit(() -> publish(draft, trace));
                assertTrue(awaitTransactionLock(lockObserver, transactionId), "Publication must wait for the course row");
                writer.commit();
                var response = result(publishing.get(5, TimeUnit.SECONDS), 200, 2);
                assertEquals("RACE-WINNER", response.required("courseCode").asString());
                assertEquals("RACE-WINNER", JSON.readTree(outbox(draft.section()).body())
                        .required("data").required("courseCode").asString());
            }
        }

        @Test
        void outboxFailureRollsBack() throws Exception {
            var draft = draft();
            var trace = UUID.randomUUID();
            failInsert("outbox_events", "section_publish_test_outbox_failure", trace);
            assertError(publish(draft, trace), 500, "INTERNAL_ERROR");
            assertDraft(draft);
            assertEquals(0, count("SELECT count(*) FROM audit_records WHERE correlation_id = ?", trace));
            result(publish(draft, UUID.randomUUID()), 200, 2);
        }

        @Test
        void auditFailureRollsBackPublicationAndOutbox() throws Exception {
            var draft = draft();
            var trace = UUID.randomUUID();
            failInsert("audit_records", "section_publish_test_audit_failure", trace);
            assertError(publish(draft, trace), 500, "INTERNAL_ERROR");
            assertDraft(draft);
            assertEquals(0, count("SELECT count(*) FROM audit_records WHERE correlation_id = ?", trace));
        }

        private Draft draft() throws Exception {
            var term = result(post(TERMS, UUID.randomUUID(), term(UUID.randomUUID().toString())), 201, 1);
            var courseBody = JSON.createObjectNode().put("code", UUID.randomUUID().toString())
                    .put("name", "Café \ud83d\udcda\u001b").put("defaultCredits", 3);
            var course = result(post(COURSES, UUID.randomUUID(), courseBody.toString()), 201, 1);
            var created = result(post(SECTIONS, UUID.randomUUID(), """
                    {"termId":"%s","courseId":"%s","sectionCode":"SEC","credits":3,"capacity":10,"scheduleSlots":[
                     {"dayOfWeek":2,"startTime":"09:00:00","endTime":"10:00:00"},
                     {"dayOfWeek":2,"startTime":"08:00:00","endTime":"09:00:00"}]}
                    """.formatted(term.required("termId").asString(), course.required("courseId").asString())), 201, 1);
            return new Draft(UUID.fromString(created.required("sectionId").asString()),
                    UUID.fromString(term.required("termId").asString()), UUID.fromString(course.required("courseId").asString()));
        }

        private void assertRepeat(Draft draft, JsonNode first) throws Exception {
            var trace = UUID.randomUUID();
            assertEquals(first, result(publish(draft, trace), 200, 2));
            assertEquals(0, count("SELECT count(*) FROM audit_records WHERE correlation_id = ?", trace));
            assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ?", draft.section()));
        }

        private void assertDraft(Draft draft) throws Exception {
            assertEquals(1, count("""
                    SELECT count(*) FROM sections WHERE section_id = ? AND publication_status = 'DRAFT'
                        AND snapshot_hash IS NULL AND published_at IS NULL AND version = 1
                    """, draft.section()));
            assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ?", draft.section()));
        }

        private String sectionRow(UUID id) throws Exception {
            try (var db = connection(); var sql = db.prepareStatement("SELECT to_jsonb(s)::text FROM sections s WHERE section_id = ?")) {
                sql.setObject(1, id);
                try (var rows = sql.executeQuery()) {
                    assertTrue(rows.next());
                    return rows.getString(1);
                }
            }
        }

        private PublishEvent outbox(UUID id) throws Exception {
            try (var db = connection(); var sql = db.prepareStatement("""
                    SELECT event_id, payload::text, payload_hash, routing_key, status
                    FROM outbox_events WHERE aggregate_id = ?
                    """)) {
                sql.setObject(1, id);
                try (var rows = sql.executeQuery()) {
                    assertTrue(rows.next());
                    var event = new PublishEvent(rows.getObject(1, UUID.class), rows.getString(2), rows.getString(3),
                            rows.getString(4), rows.getString(5));
                    assertFalse(rows.next());
                    return event;
                }
            }
        }

        private boolean awaitTransactionLock(Connection observer, String transactionId) throws Exception {
            var deadline = Instant.now().plusSeconds(3);
            try (var query = observer.prepareStatement("""
                    SELECT EXISTS (SELECT 1 FROM pg_locks WHERE locktype = 'transactionid'
                        AND transactionid::text = ? AND NOT granted)
                    """)) {
                query.setString(1, transactionId);
                do {
                    try (var rows = query.executeQuery()) {
                        assertTrue(rows.next());
                        if (rows.getBoolean(1)) {
                            return true;
                        }
                    }
                    Thread.sleep(20);
                } while (Instant.now().isBefore(deadline));
            }
            return false;
        }

        private void lockManifest(UUID term) throws Exception {
            try (var db = connection(); var query = db.prepareStatement("""
                    UPDATE terms SET preparation_status = 'PREPARING', manifest_version = 1,
                        manifest_hash = repeat('a', 64), manifest_payload = '{}'::jsonb WHERE term_id = ?
                    """)) {
                query.setObject(1, term);
                assertEquals(1, query.executeUpdate());
            }
        }

        private void failInsert(String table, String constraint, UUID trace) throws Exception {
            try (var db = connection(); var sql = db.createStatement()) {
                sql.execute("ALTER TABLE " + table + " ADD CONSTRAINT " + constraint
                        + " CHECK (correlation_id <> '" + trace + "')");
            }
        }

        private String hash(JsonNode value) throws Exception {
            var canonical = new JsonCanonicalizer(value.toString()).getEncodedUTF8();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical));
        }

        private HttpResponse<String> publish(Draft draft, UUID trace) throws Exception {
            return post(publishPath(draft), trace, "{}");
        }

        private String publishPath(Draft draft) {
            return SECTIONS + "/" + draft.section() + "/publish";
        }

        private record Draft(UUID section, UUID term, UUID course) {}
        private record PublishEvent(UUID id, String body, String hash, String routingKey, String status) {}
    }

    @Nested
    class PrepareIT {
        private static final String SECTIONS = "/api/v1/admin/sections";

        @Test
        void missingPublishedSectionRejects() throws Exception {
            UUID term = newTerm();
            var empty = UUID.randomUUID();
            assertError(prepare(term, empty), 409, "TERM_NOT_READY");
            assertAudit(empty, term, "TERM_PREPARE", "REJECTED", "TERM_NOT_READY");
            UUID course = newCourse();
            publish(newSection(term, course));
            newSection(term, course);
            assertError(prepare(term, UUID.randomUUID()), 409, "TERM_NOT_READY");
            assertEquals(0, count("SELECT count(*) FROM preparation_jobs WHERE term_id = ?", term));
            assertEquals("DRAFT", termRow(term).required("preparation_status").asString());
        }

        @Test
        void sameJobOnRetry() throws Exception {
            UUID term = newTerm();
            publish(newSection(term, newCourse()));
            var trace = UUID.randomUUID();
            var first = accepted(prepare(term, trace), term);
            var retry = accepted(prepare(term, UUID.randomUUID()), term);
            assertEquals(first, retry);
            assertEquals(1, count("SELECT count(*) FROM preparation_jobs WHERE term_id = ?", term));
            assertEquals(1, count("""
                    SELECT count(*) FROM audit_records WHERE resource_id = ? AND action = 'TERM_PREPARE'
                    AND outcome = 'SUCCESS'
                    """, term));
            assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ?", term));
            assertAudit(trace, term, "TERM_PREPARE", "SUCCESS", null);
            try (var db = connection(); var sql = db.prepareStatement(
                    "SELECT status, attempts, metadata->>'jobId' FROM preparation_jobs j "
                            + "JOIN audit_records a ON a.resource_id = j.term_id WHERE a.correlation_id = ?")) {
                sql.setObject(1, trace);
                try (var rows = sql.executeQuery()) {
                    assertTrue(rows.next());
                    assertEquals("PENDING", rows.getString(1));
                    assertEquals(0, rows.getInt(2));
                    assertEquals(first.required("jobId").asString(), rows.getString(3));
                    assertFalse(rows.next());
                }
            }
        }

        @Test
        void manifestImmutable() throws Exception {
            UUID term = newTerm();
            UUID course = newCourse();
            UUID one = newSection(term, course);
            UUID two = newSection(term, course);
            publish(two);
            publish(one);
            accepted(prepare(term, UUID.randomUUID()), term);

            var prepared = termRow(term);
            var manifest = prepared.required("manifest_payload");
            var snapshots = manifest.required("expectedSections");
            assertEquals(2, snapshots.size());
            assertEquals(List.of(one.toString(), two.toString()).stream().sorted().toList(),
                    List.of(snapshots.get(0).required("sectionId").asString(),
                            snapshots.get(1).required("sectionId").asString()));
            assertEquals(term.toString(), manifest.required("termId").asString());
            assertEquals(1, manifest.required("manifestVersion").asInt());
            assertEquals("2027-01-01T00:00:00Z", manifest.required("registrationOpenAt").asString());
            for (var snapshot : snapshots) {
                try (var db = connection(); var sql = db.prepareStatement("""
                        SELECT version, snapshot_hash FROM sections WHERE section_id = ?
                        """)) {
                    sql.setObject(1, UUID.fromString(snapshot.required("sectionId").asString()));
                    try (var rows = sql.executeQuery()) {
                        assertTrue(rows.next());
                        assertEquals(rows.getLong(1), snapshot.required("snapshotVersion").asLong());
                        assertEquals(rows.getString(2), snapshot.required("snapshotHash").asString());
                    }
                }
            }
            var canonical = new JsonCanonicalizer(manifest.toString()).getEncodedUTF8();
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical));
            assertEquals(hash, prepared.required("manifest_hash").asString());
            assertEquals(1, count("SELECT count(*) FROM preparation_jobs WHERE manifest_hash = ?", hash));
            assertError(send("PATCH", TERMS + "/" + term, admin, "\"2\"", UUID.randomUUID(),
                    "{\"name\":\"new name\"}"), 409, "IMMUTABLE_RESOURCE");
            assertError(send("PATCH", SECTIONS + "/" + one, admin, "\"2\"", UUID.randomUUID(),
                    "{\"capacity\":5}"), 409, "IMMUTABLE_RESOURCE");
            try (var db = connection(); var sql = db.prepareStatement(
                    "UPDATE terms SET manifest_payload = '{}'::jsonb WHERE term_id = ?")) {
                sql.setObject(1, term);
                var rejected = org.junit.jupiter.api.Assertions.assertThrows(java.sql.SQLException.class, sql::executeUpdate);
                assertEquals("23514", rejected.getSQLState());
            }
            assertEquals(prepared, termRow(term));
        }

        @Test
        void addSectionRace() throws Exception {
            UUID term = newTerm();
            UUID course = newCourse();
            publish(newSection(term, course));
            try (var pause = connection(); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                pause.setAutoCommit(false);
                try (var sql = pause.createStatement()) {
                    sql.execute("LOCK TABLE preparation_jobs IN ACCESS EXCLUSIVE MODE");
                }
                var preparing = pool.submit(() -> prepare(term, UUID.randomUUID()));
                java.util.concurrent.Future<HttpResponse<String>> adding;
                try {
                    awaitBusy("preparation_jobs");
                    adding = pool.submit(() -> post(SECTIONS, UUID.randomUUID(), section(term, course)));
                    awaitBusy("terms");
                } finally {
                    pause.rollback();
                }
                accepted(preparing.get(5, TimeUnit.SECONDS), term);
                assertError(adding.get(5, TimeUnit.SECONDS), 409, "IMMUTABLE_RESOURCE");
            }
            assertEquals(1, count("SELECT count(*) FROM sections WHERE term_id = ?", term));
        }

        @Test
        void prepareAuditFailureRollsBackJobAndManifest() throws Exception {
            UUID term = newTerm();
            publish(newSection(term, newCourse()));
            var trace = UUID.randomUUID();
            var before = termRow(term);
            try (var db = connection(); var sql = db.createStatement()) {
                sql.execute("ALTER TABLE audit_records ADD CONSTRAINT reject_prepare_audit CHECK (correlation_id <> '%s')"
                        .formatted(trace));
                try {
                    assertError(prepare(term, trace), 500, "INTERNAL_ERROR");
                    assertEquals(before, termRow(term));
                    assertEquals(0, count("SELECT count(*) FROM preparation_jobs WHERE term_id = ?", term));
                    assertEquals(0, count("SELECT count(*) FROM audit_records WHERE correlation_id = ?", trace));
                } finally {
                    sql.execute("ALTER TABLE audit_records DROP CONSTRAINT reject_prepare_audit");
                }
            }
            accepted(prepare(term, UUID.randomUUID()), term);
        }

        private void awaitBusy(String table) throws Exception {
            var deadline = Instant.now().plusSeconds(2);
            try (var db = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                    postgres.getPassword()); var sql = db.prepareStatement("""
                    SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE usename = 'catalog_runtime'
                        AND wait_event_type = 'Lock' AND query LIKE ?)
                    """)) {
                sql.setString(1, "%" + table + "%");
                while (Instant.now().isBefore(deadline)) {
                    try (var rows = sql.executeQuery()) {
                        assertTrue(rows.next());
                        if (rows.getBoolean(1)) {
                            return;
                        }
                    }
                    Thread.sleep(15);
                }
            }
            throw new AssertionError("No Catalog request waiting on " + table);
        }

        private JsonNode termRow(UUID termId) throws Exception {
            try (var db = connection(); var sql = db.prepareStatement("""
                    SELECT to_jsonb(t)::text FROM terms t WHERE term_id = ?
                    """)) {
                sql.setObject(1, termId);
                try (var rows = sql.executeQuery()) {
                    assertTrue(rows.next());
                    return JSON.readTree(rows.getString(1));
                }
            }
        }

        private HttpResponse<String> prepare(UUID termId, UUID trace) throws Exception {
            return post(TERMS + "/" + termId + "/prepare", trace, "{}");
        }

        private JsonNode accepted(HttpResponse<String> reply, UUID termId) {
            assertEquals(202, reply.statusCode(), reply.body());
            assertEquals(TERMS + "/" + termId + "/registration-status", reply.headers().firstValue("Location").orElseThrow());
            var result = JSON.readTree(reply.body());
            assertEquals(termId.toString(), result.required("termId").asString());
            assertEquals("PREPARING", result.required("preparationStatus").asString());
            UUID.fromString(result.required("jobId").asString());
            return result;
        }

        private UUID newTerm() throws Exception {
            return UUID.fromString(result(post(TERMS, UUID.randomUUID(), term(UUID.randomUUID().toString())), 201, 1)
                    .required("termId").asString());
        }

        private UUID newCourse() throws Exception {
            return UUID.fromString(result(post(COURSES, UUID.randomUUID(), course(UUID.randomUUID().toString(), 3)), 201, 1)
                    .required("courseId").asString());
        }

        private UUID newSection(UUID termId, UUID courseId) throws Exception {
            return UUID.fromString(result(post(SECTIONS, UUID.randomUUID(), section(termId, courseId)), 201, 1)
                    .required("sectionId").asString());
        }

        private void publish(UUID sectionId) throws Exception {
            result(post(SECTIONS + "/" + sectionId + "/publish", UUID.randomUUID(), "{}"), 200, 2);
        }

        private String section(UUID termId, UUID courseId) {
            return """
                    {"termId":"%s","courseId":"%s","sectionCode":"%s","credits":3,"capacity":30,
                     "scheduleSlots":[{"dayOfWeek":1,"startTime":"08:00:00","endTime":"10:00:00"}]}
                    """.formatted(termId, courseId, UUID.randomUUID());
        }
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
