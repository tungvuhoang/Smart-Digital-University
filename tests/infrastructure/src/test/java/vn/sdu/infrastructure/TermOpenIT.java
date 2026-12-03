package vn.sdu.infrastructure;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.ConnectionFactory;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import org.erdtman.jcs.JsonCanonicalizer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;

class TermOpenIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private static FoundationCompose foundation;
    private static PostgreSQLContainer<?> postgres;
    private static RabbitMQContainer rabbit;
    private static Process enrollment;
    private static Process catalog;
    private static URI enrollmentOrigin;
    private static URI catalogOrigin;
    private static String issuer;
    private static String admin;
    private static String caller;
    private static ConnectionFactory broker;

    @TempDir
    static Path directory;

    @BeforeAll
    static void start() throws Exception {
        Path enrollmentJar = jar("enrollment");
        try (var artifact = new JarFile(enrollmentJar.toFile())) {
            assertNotNull(artifact.getManifest().getMainAttributes().getValue("Main-Class"),
                    "Enrollment must expose its authenticated lifecycle endpoint as an executable service");
        }
        Path secrets = Files.createDirectory(directory.resolve("db"));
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
        for (String service : List.of("catalog", "enrollment")) {
            Flyway.configure().dataSource(database(service), service + "_migration", secret(service, "migration"))
                    .locations("filesystem:" + ROOT.resolve("services/" + service + "/src/main/resources/db/migration"))
                    .load().migrate();
        }

        String brokerSecret = UUID.randomUUID().toString();
        var catalogRabbitSecret = Files.writeString(directory.resolve("catalog-rabbit"), UUID.randomUUID().toString());
        rabbit = new RabbitMQContainer(LockedImages.rabbitmq()).withAdminUser("term_it").withAdminPassword(brokerSecret)
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/rabbitmq/definitions.json")),
                        "/tmp/sdu-definitions.json");
        rabbit.start();
        rabbitCommand("import_definitions", "/tmp/sdu-definitions.json");
        rabbitCommand("set_permissions", "-p", "sdu", "term_it", ".*", ".*", ".*");
        rabbitCommand("add_user", "sdu_catalog", Files.readString(catalogRabbitSecret));
        rabbitCommand("set_permissions", "-p", "sdu", "sdu_catalog", "^$", "^$", "^sdu\\.catalog\\.events\\.v1$");
        broker = new ConnectionFactory();
        broker.setHost(rabbit.getHost());
        broker.setPort(rabbit.getAmqpPort());
        broker.setVirtualHost("sdu");
        broker.setUsername("term_it");
        broker.setPassword(brokerSecret);
        broker.setAutomaticRecoveryEnabled(false);

        foundation = new FoundationCompose(Files.createDirectory(directory.resolve("foundation")));
        foundation.up();
        issuer = foundation.issuer();
        enrollmentOrigin = availableOrigin();
        catalogOrigin = availableOrigin();
        enrollment = launch("enrollment", enrollmentOrigin, Map.of("SDU_ENROLLMENT_CLOSE_SCHEDULER_ENABLED", "false"));
        catalog = launch("catalog", catalogOrigin, Map.of(
                "SDU_CATALOG_ENROLLMENT_BASE_URL", enrollmentOrigin.toString(),
                "SDU_CATALOG_CLIENT_SECRET_FILE", directory.resolve("foundation/migration/SDU_CATALOG_CLIENT_SECRET").toString(),
                "SDU_CATALOG_INBOX_ENABLED", "true", "SDU_CATALOG_RABBIT_PASSWORD_FILE", catalogRabbitSecret.toString(),
                "SDU_RABBIT_HOST", rabbit.getHost(), "SDU_RABBIT_PORT", Integer.toString(rabbit.getAmqpPort())));
        awaitHttp(enrollment, enrollmentOrigin, "enrollment");
        awaitHttp(catalog, catalogOrigin, "catalog");
        admin = foundation.academicAdminToken();
        caller = foundation.serviceToken("catalog", "enrollment.term.manage");
    }

    @AfterAll
    static void stop() throws Exception {
        try {
            stop(catalog);
            stop(enrollment);
            Path journal = directory.resolve("enrollment.log");
            if (Files.isRegularFile(journal)) {
                try (var lines = Files.lines(journal)) {
                    lines.filter(line -> line.contains("Enrollment term open unavailable correlationId="))
                            .forEach(System.out::println);
                }
            }
        } finally {
            try {
                if (rabbit != null) rabbit.stop();
                if (postgres != null) postgres.stop();
            } finally {
                if (foundation != null) foundation.close();
            }
        }
    }

    @Test
    void beforeWindow() throws Exception {
        var term = seed(clock().plusSeconds(60), clock().plusSeconds(120), true);
        var trace = UUID.randomUUID();
        assertError(open(catalogOrigin, term.id(), admin, trace), 409, "REGISTRATION_NOT_OPEN");
        assertAudit("catalog", term.id(), trace, claim(admin, "sub"), "REJECTED", "REGISTRATION_NOT_OPEN");
        assertAudit("enrollment", term.id(), trace, claim(caller, "sub"), "REJECTED", "REGISTRATION_NOT_OPEN");
        assertEquals("READY", status("enrollment", term.id()));
        assertEquals(0, openedEvents(term.id()));
    }

    @Test
    void missingReady() throws Exception {
        var now = clock();
        var term = seed(now.minusSeconds(60), now.plusSeconds(60), false);
        assertError(open(catalogOrigin, term.id(), admin, UUID.randomUUID()), 409, "TERM_NOT_READY");
        assertEquals("PREPARING", status("enrollment", term.id()));
        assertEquals(0, openedEvents(term.id()));
    }

    @Test
    void rechecksLedgerUnderTermLock() throws Exception {
        var now = clock();
        var term = seed(now.minusSeconds(30), now.plusSeconds(60), true);
        try (var db = connection("enrollment", "migration")) {
            update(db, "DELETE FROM seat_ledger WHERE section_id=?", term.section());
        }
        assertError(open(enrollmentOrigin, term.id(), caller, UUID.randomUUID()), 409, "TERM_NOT_READY");
        assertEquals("READY", status("enrollment", term.id()));
        assertEquals(0, openedEvents(term.id()));
    }

    @Test
    void validOpenOnce() throws Exception {
        var now = clock();
        var term = seed(now.minusSeconds(60), now.plusSeconds(60), true);
        var trace = UUID.randomUUID();
        var response = open(catalogOrigin, term.id(), admin, trace);
        assertEquals(200, response.statusCode(), response.body());
        var state = JSON.readTree(response.body());
        assertEquals("OPEN", state.required("status").asString());
        assertEquals(3, state.required("version").asLong());
        assertTrue(state.required("closureId").isNull());
        assertEquals(state, JSON.readTree(open(catalogOrigin, term.id(), admin, UUID.randomUUID()).body()));
        assertEquals(1, openedEvents(term.id()));
        assertAudit("catalog", term.id(), trace, claim(admin, "sub"), "SUCCESS", null);
        assertAudit("enrollment", term.id(), trace, claim(caller, "sub"), "SUCCESS", null);
        var event = JSON.readTree(scalar("enrollment", "SELECT payload::text FROM outbox_events WHERE aggregate_id=?", term.id()).toString());
        assertEquals(trace.toString(), event.required("correlationId").asString());
        assertEquals(3, event.required("aggregateVersion").asLong());
        assertEquals(event.required("occurredAt"), event.required("data").required("openedAt"));
        var digest = scalar("enrollment", "SELECT payload_hash FROM outbox_events WHERE aggregate_id=?", term.id());
        assertEquals(hash(event.toString()), digest);
        publish(event, "university.enrollment.term-opened.v1");
        awaitCatalog(term.id(), "OPEN");
    }

    @Test
    void concurrentOpen() throws Exception {
        var now = clock();
        var term = seed(now.minusSeconds(30), now.plusSeconds(60), true);
        try (var lock = connection("enrollment", "runtime"); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            lock.setAutoCommit(false);
            lockTerm(lock, term.id());
            var first = pool.submit(() -> open(enrollmentOrigin, term.id(), caller, UUID.randomUUID()));
            var second = pool.submit(() -> open(enrollmentOrigin, term.id(), caller, UUID.randomUUID()));
            try {
                awaitLockWaiter();
            } finally {
                lock.rollback();
            }
            var a = first.get(8, TimeUnit.SECONDS);
            var b = second.get(8, TimeUnit.SECONDS);
            assertEquals(200, a.statusCode(), a.body());
            assertEquals(200, b.statusCode(), b.body());
            assertEquals(JSON.readTree(a.body()), JSON.readTree(b.body()));
        }
        assertEquals(1, openedEvents(term.id()));
    }

    @Test
    void decisionUsesDatabaseClockAfterWaitingForTerm() throws Exception {
        assertEquals(404, open(enrollmentOrigin, UUID.randomUUID(), caller, UUID.randomUUID()).statusCode());
        var start = clock().plusSeconds(3);
        var term = seed(start, start.plusSeconds(60), true);
        try (var lock = connection("enrollment", "runtime"); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            lock.setAutoCommit(false);
            lockTerm(lock, term.id());
            while (clock().isBefore(start.minusMillis(600))) Thread.sleep(10);
            var pending = pool.submit(() -> open(enrollmentOrigin, term.id(), caller, UUID.randomUUID()));
            try {
                awaitLockWaiter();
                assertTrue(clock().isBefore(start), "Request must start waiting before the opening instant");
                while (clock().isBefore(start)) Thread.sleep(10);
            } finally {
                lock.rollback();
            }
            var result = pending.get(8, TimeUnit.SECONDS);
            assertEquals(200, result.statusCode(), result.body());
        }
        Instant opened = ((java.sql.Timestamp) scalar("enrollment", "SELECT opened_at FROM enrollment_terms WHERE term_id=?",
                term.id())).toInstant();
        assertFalse(opened.isBefore(start));
    }

    @Test
    void closedBeforeOpenedKeepsClosed() throws Exception {
        var now = clock();
        var term = seed(now.minusSeconds(120), now.minusSeconds(60), true);
        var closed = lifecycleEvent("closed", term);
        var opened = lifecycleEvent("opened", term);
        publish(closed, "university.enrollment.term-closed.v1");
        publish(opened, "university.enrollment.term-opened.v1");
        UUID openedId = UUID.fromString(opened.required("eventId").asString());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        Object outcome;
        do {
            outcome = scalar("catalog", "SELECT outcome FROM inbox_events WHERE event_id=?", openedId);
            if (outcome == null) Thread.sleep(20);
        } while (outcome == null && System.nanoTime() < deadline);
        assertEquals("IGNORED_STALE", outcome);
        assertEquals("CLOSED", status("catalog", term.id()));
        assertEquals(4L, scalar("catalog", "SELECT registration_version FROM terms WHERE term_id=?", term.id()));
    }

    @Test
    void invalidStatesAndIntegrityBlock() throws Exception {
        var now = clock();
        var expired = seed(now.minusSeconds(80), now.minusSeconds(20), true);
        assertError(open(enrollmentOrigin, expired.id(), caller, UUID.randomUUID()), 409, "REGISTRATION_CLOSED");
        try (var db = connection("enrollment", "runtime")) {
            update(db, """
                    UPDATE enrollment_terms SET lifecycle_status='CLOSED',lifecycle_version=3,closure_id=?,
                       final_registration_count=0,final_snapshot_hash=?,closed_at=clock_timestamp() WHERE term_id=?
                    """, UUID.randomUUID(), hash("[]"), expired.id());
        }
        assertError(open(enrollmentOrigin, expired.id(), caller, UUID.randomUUID()), 409, "REGISTRATION_CLOSED");
        var blocked = seed(now.minusSeconds(30), now.plusSeconds(60), true);
        try (var db = connection("enrollment", "runtime")) {
            update(db, """
                    INSERT INTO integrity_blocks (block_id,term_id,scope,resource_id,reason,evidence)
                    VALUES (?,?,'SECTION',?,'MANIFEST_SNAPSHOT_MISMATCH','{}')
                    """, UUID.randomUUID(), blocked.id(), blocked.section());
        }
        assertError(open(catalogOrigin, blocked.id(), admin, UUID.randomUUID()), 503, "RESOURCE_INTEGRITY_BLOCKED");
        assertEquals("READY", status("enrollment", blocked.id()));
        assertEquals(0, openedEvents(blocked.id()));
    }

    @Test
    void auditFailureRollsBackOpenAndOutbox() throws Exception {
        var now = clock();
        var term = seed(now.minusSeconds(30), now.plusSeconds(60), true);
        UUID trace = UUID.randomUUID();
        try (var lock = connection("enrollment", "migration")) {
            lock.setAutoCommit(false);
            try (var statement = lock.createStatement()) {
                statement.execute("LOCK TABLE audit_records IN SHARE MODE");
            }
            try {
                var response = open(enrollmentOrigin, term.id(), caller, trace);
                assertEquals(503, response.statusCode(), response.body());
                assertFalse(response.body().contains("audit_records"));
                assertEquals("READY", status("enrollment", term.id()));
                assertEquals(0, openedEvents(term.id()));
            } finally {
                lock.rollback();
            }
        }
        assertNull(scalar("enrollment", "SELECT outcome FROM audit_records WHERE correlation_id=?", trace));
        assertEquals(200, open(enrollmentOrigin, term.id(), caller, UUID.randomUUID()).statusCode());
    }

    @Test
    void verifiesScopesAndIgnoresActorHeaders() throws Exception {
        var now = clock();
        var term = seed(now.minusSeconds(30), now.plusSeconds(60), true);
        assertEquals(401, open(enrollmentOrigin, term.id(), null, UUID.randomUUID()).statusCode());
        assertEquals(403, open(enrollmentOrigin, term.id(), admin, UUID.randomUUID()).statusCode());
        String readToken = foundation.serviceToken("catalog", "enrollment.term.read");
        assertEquals(403, open(enrollmentOrigin, term.id(), readToken, UUID.randomUUID()).statusCode());
        assertEquals(403, open(catalogOrigin, term.id(), foundation.financeAdminToken(), UUID.randomUUID()).statusCode());
        UUID trace = UUID.randomUUID();
        assertEquals(200, open(catalogOrigin, term.id(), admin, trace).statusCode());
        assertAudit("catalog", term.id(), trace, claim(admin, "sub"), "SUCCESS", null);
        assertAudit("enrollment", term.id(), trace, claim(caller, "sub"), "SUCCESS", null);
    }

    @Nested
    class TermCloseEndpointIT {
        @Test
        void catalogCloseUsesVerifiedActorsAndCorrelation() throws Exception {
            var now = clock();
            var early = seed(now.minusSeconds(3600), now.plusSeconds(60), true);
            var earlyTrace = UUID.randomUUID();
            assertError(lifecycle(catalogOrigin, early.id(), admin, earlyTrace, "close"), 409, "CLOSING_NOT_ALLOWED_YET");
            assertLifecycleAudit("catalog", early.id(), earlyTrace, issuer, claim(admin, "sub"), "TERM_CLOSE",
                    "REJECTED", "CLOSING_NOT_ALLOWED_YET");
            assertLifecycleAudit("enrollment", early.id(), earlyTrace, issuer, claim(caller, "sub"), "TERM_CLOSE",
                    "REJECTED", "CLOSING_NOT_ALLOWED_YET");
            assertEquals(0, closedEvents(early.id()));

            var due = seed(now.minusSeconds(3600), now.minusSeconds(60), true);
            var trace = UUID.randomUUID();
            assertEquals(403, lifecycle(catalogOrigin, due.id(), foundation.financeAdminToken(), trace, "close").statusCode());
            assertEquals(403, lifecycle(enrollmentOrigin, due.id(), admin, trace, "close").statusCode());
            var readToken = foundation.serviceToken("catalog", "enrollment.term.read");
            assertEquals(403, lifecycle(enrollmentOrigin, due.id(), readToken, trace, "close").statusCode());
            var result = lifecycle(catalogOrigin, due.id(), admin, trace, "close");
            assertEquals(200, result.statusCode(), result.body());
            assertEquals(trace.toString(), result.headers().firstValue("X-Correlation-Id").orElseThrow());
            var state = JSON.readTree(result.body());
            assertEquals("CLOSED", state.required("status").asString());
            assertEquals(due.id().toString(), state.required("termId").asString());
            var closureId = UUID.fromString(state.required("closureId").asString());
            assertEquals(closureId, scalar("enrollment", "SELECT closure_id FROM enrollment_terms WHERE term_id=?", due.id()));
            assertEquals(3, state.required("version").asLong());
            assertEquals(0, state.required("registrationCount").asInt());
            assertEquals(hash("[]"), state.required("snapshotHash").asString());
            assertEquals(state, JSON.readTree(enrollmentRead("/internal/v1/terms/" + due.id()
                    + "/registration-status", readToken, 200)));
            var snapshotToken = foundation.serviceToken("billing", "enrollment.snapshot.read");
            var snapshotPath = "/internal/v1/terms/" + due.id() + "/registrations?closureId=" + closureId;
            var snapshot = JSON.readTree(enrollmentRead(snapshotPath, snapshotToken, 200));
            assertEquals(closureId.toString(), snapshot.required("closureId").asString());
            assertEquals(0, snapshot.required("totalRegistrations").asInt());
            assertTrue(snapshot.required("items").isEmpty());
            assertTrue(snapshot.required("nextCursor").isNull());
            enrollmentRead(snapshotPath, readToken, 403);
            enrollmentRead(snapshotPath, admin, 403);
            assertEquals("INVALID_CURSOR", JSON.readTree(enrollmentRead(snapshotPath + "&cursor=%21",
                    snapshotToken, 400)).required("code").asString());
            assertEquals(state, JSON.readTree(lifecycle(catalogOrigin, due.id(), admin, UUID.randomUUID(), "close").body()));
            assertEquals(1, closedEvents(due.id()));
            assertNotEquals(claim(admin, "sub"), claim(caller, "sub"));
            assertLifecycleAudit("catalog", due.id(), trace, issuer, claim(admin, "sub"), "TERM_CLOSE", "SUCCESS", null);
            assertLifecycleAudit("enrollment", due.id(), trace, issuer, claim(caller, "sub"), "TERM_CLOSE", "SUCCESS", null);

            var payload = JSON.readTree((String) scalar("enrollment", """
                    SELECT payload::text FROM outbox_events WHERE aggregate_id=? AND event_type='TermRegistrationClosed.v1'
                    """, due.id()));
            assertEquals(trace.toString(), payload.required("correlationId").asString());
            assertEquals(closureId.toString(), payload.required("data").required("closureId").asString());
            publish(payload, "university.enrollment.term-closed.v1");
            awaitCatalog(due.id(), "CLOSED");
            assertEquals(closureId, scalar("catalog", "SELECT closure_id FROM terms WHERE term_id=?", due.id()));
        }

        @Test
        void auditRollback() throws Exception {
            var now = clock();
            var due = seed(now.minusSeconds(3600), now.minusSeconds(60), true);
            var trace = UUID.randomUUID();
            try (var owner = connection("enrollment", "migration"); var sql = owner.createStatement()) {
                sql.execute("""
                        CREATE SEQUENCE close_audit_observed;
                        GRANT USAGE ON SEQUENCE close_audit_observed TO enrollment_runtime;
                        CREATE FUNCTION fail_close_audit() RETURNS trigger LANGUAGE plpgsql AS $$
                        BEGIN
                            IF NEW.correlation_id='%s'::uuid AND NEW.action='TERM_CLOSE' AND NEW.outcome='SUCCESS' THEN
                                IF EXISTS (SELECT FROM enrollment_terms WHERE term_id=NEW.resource_id AND lifecycle_status='CLOSED'
                                    AND lifecycle_version=3 AND closure_id IS NOT NULL AND final_registration_count=0
                                    AND final_snapshot_hash IS NOT NULL)
                                    AND EXISTS (SELECT FROM outbox_events WHERE aggregate_id=NEW.resource_id
                                        AND event_type='TermRegistrationClosed.v1') THEN
                                    PERFORM nextval('close_audit_observed');
                                END IF;
                                RAISE EXCEPTION 'injected close audit failure' USING ERRCODE='23514';
                            END IF;
                            RETURN NEW;
                        END $$;
                        CREATE TRIGGER fail_close_audit BEFORE INSERT ON audit_records
                            FOR EACH ROW EXECUTE FUNCTION fail_close_audit();
                        """.formatted(trace));
                try {
                    assertError(lifecycle(catalogOrigin, due.id(), admin, trace, "close"), 503, "DEPENDENCY_UNAVAILABLE");
                    try (var observed = sql.executeQuery("SELECT is_called FROM close_audit_observed")) {
                        assertTrue(observed.next() && observed.getBoolean(1));
                    }
                    assertEquals("READY", status("enrollment", due.id()));
                    assertEquals(2L, scalar("enrollment", "SELECT lifecycle_version FROM enrollment_terms WHERE term_id=?", due.id()));
                    assertNull(scalar("enrollment", "SELECT closure_id FROM enrollment_terms WHERE term_id=?", due.id()));
                    assertEquals(0, closedEvents(due.id()));
                    assertEquals(0L, scalar("enrollment", "SELECT count(*) FROM audit_records WHERE correlation_id=?", trace));
                    assertLifecycleAudit("catalog", due.id(), trace, issuer, claim(admin, "sub"), "TERM_CLOSE",
                            "FAILED", "DEPENDENCY_UNAVAILABLE");
                } finally {
                    sql.execute("""
                            DROP TRIGGER fail_close_audit ON audit_records;
                            DROP FUNCTION fail_close_audit();
                            DROP SEQUENCE close_audit_observed;
                            """);
                }
            }
            assertEquals(200, lifecycle(catalogOrigin, due.id(), admin, UUID.randomUUID(), "close").statusCode());
            assertEquals(1, closedEvents(due.id()));
        }

        @Test
        void schedulerRecovery() throws Exception {
            URI origin = availableOrigin();
            var scheduler = Map.of("SDU_ENROLLMENT_CLOSE_SCHEDULER_ENABLED", "true",
                    "SDU_ENROLLMENT_SCHEDULER_ISSUER", "urn:sdu:enrollment:test",
                    "SDU_ENROLLMENT_SCHEDULER_SUBJECT", "term-close-test-scheduler");
            var beforeRestart = launch("enrollment", origin, scheduler);
            Term term;
            try {
                awaitHttp(beforeRestart, origin, "enrollment");
                var now = clock();
                term = seed(now.minusSeconds(3600), now.plusSeconds(4), true);
                assertEquals("READY", status("enrollment", term.id()));
            } finally {
                stop(beforeRestart);
                assertTrue(beforeRestart.waitFor(5, TimeUnit.SECONDS));
            }
            while (clock().isBefore(term.close())) Thread.sleep(20);
            assertEquals("READY", status("enrollment", term.id()));
            assertEquals(0, closedEvents(term.id()));
            var afterRestart = launch("enrollment", origin, scheduler);
            try {
                awaitHttp(afterRestart, origin, "enrollment");
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                while (!"CLOSED".equals(status("enrollment", term.id()))) {
                    assertTrue(System.nanoTime() < until, "Scheduler did not recover READY term after restart");
                    Thread.sleep(25);
                }
                var trace = (UUID) scalar("enrollment", """
                        SELECT correlation_id FROM outbox_events WHERE aggregate_id=? AND event_type='TermRegistrationClosed.v1'
                        """, term.id());
                assertLifecycleAudit("enrollment", term.id(), trace, "urn:sdu:enrollment:test", "term-close-test-scheduler",
                        "TERM_CLOSE", "SUCCESS", null);
                assertEquals(1, closedEvents(term.id()));
            } finally {
                stop(afterRestart);
            }
        }
    }

    private static String enrollmentRead(String path, String token, int status) throws Exception {
        var request = HttpRequest.newBuilder(enrollmentOrigin.resolve(path))
                .header("Authorization", "Bearer " + token).GET().build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        return response.body();
    }

    private static long closedEvents(UUID term) throws Exception {
        return (Long) scalar("enrollment", """
                SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type='TermRegistrationClosed.v1'
                """, term);
    }

    @Nested
    class CatalogReadIT {
        @Test
        void studentCannotSeeDraft() throws Exception {
            var now = clock();
            var published = seed(now.minusSeconds(30), now.plusSeconds(120), true);
            UUID draft = catalogDraft(now, List.of(UUID.randomUUID()));
            String student = foundation.studentToken();

            var terms = catalogPage("/api/v1/terms?size=100", student);
            assertTrue(ids(terms, "termId").contains(published.id().toString()));
            assertFalse(ids(terms, "termId").contains(draft.toString()));
            assertTrue(terms.required("items").valueStream()
                    .allMatch(item -> "PREPARED".equals(item.required("preparationStatus").asString())));
            var adminTerms = catalogPage("/api/v1/terms?size=100", admin);
            assertTrue(ids(adminTerms, "termId").contains(draft.toString()));
            assertError(catalogGet("/api/v1/sections?termId=" + draft, student), 404, "RESOURCE_NOT_FOUND");
            var draftSection = catalogPage("/api/v1/sections?termId=" + draft, admin).required("items").get(0);
            assertEquals("DRAFT", draftSection.required("status").asString());
            var section = catalogPage("/api/v1/sections?termId=" + published.id(), student).required("items").get(0);
            assertEquals(published.section().toString(), section.required("sectionId").asString());
            assertEquals("PUBLISHED", section.required("status").asString());
            assertEquals("07:00:00", section.required("scheduleSlots").get(0).required("startTime").asString());
            assertFalse(section.has("availableSeats"));

            assertError(catalogGet(adminStatus(draft), student), 403, "FORBIDDEN");
            var draftStatus = catalogPage(adminStatus(draft), admin);
            assertTrue(draftStatus.required("registrationStatus").isNull());
            assertEquals(0, draftStatus.required("registrationVersion").asLong());
            assertEquals(0, draftStatus.required("expectedSections").asInt());
            assertEquals(0, draftStatus.required("receivedSections").asInt());
            assertError(catalogGet("/api/v1/terms", foundation.financeAdminToken()), 403, "FORBIDDEN");
            assertError(catalogGet("/api/v1/courses", admin), 403, "FORBIDDEN");
        }

        @Test
        void paginationStable() throws Exception {
            var sections = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
            UUID term = catalogDraft(clock(), sections);
            String path = "/api/v1/sections?termId=" + term;
            var ordered = sections.stream().map(UUID::toString).sorted().toList();
            var first = catalogPage(path + "&page=0&size=2", admin);
            var second = catalogPage(path + "&page=1&size=2", admin);
            assertEquals(ordered.subList(0, 2), ids(first, "sectionId"));
            assertEquals(ordered.subList(2, 3), ids(second, "sectionId"));
            assertEquals(3, first.required("totalElements").asInt());
            assertEquals(2, second.required("totalPages").asInt());
            assertEquals(1, second.required("page").asInt());
            var empty = catalogPage(path + "&page=9007199254740991&size=100", admin);
            assertTrue(ids(empty, "sectionId").isEmpty());
            assertEquals(3, empty.required("totalElements").asInt());
            assertEquals(20, catalogPage(path, admin).required("size").asInt());

            var termIds = ids(catalogPage("/api/v1/terms?size=100", admin), "termId");
            assertEquals(termIds.stream().sorted().toList(), termIds);
            assertTrue(termIds.contains(term.toString()));
            assertEquals(termIds.subList(0, 1), ids(catalogPage("/api/v1/terms?size=1", admin), "termId"));
            assertError(catalogGet(path + "&size=101", admin), 400, "INVALID_REQUEST");
            assertError(catalogGet("/api/v1/terms?page=-1", admin), 400, "INVALID_REQUEST");
            assertError(catalogGet("/api/v1/sections", admin), 400, "INVALID_REQUEST");
            assertError(catalogGet("/api/v1/sections?termId=" + UUID.randomUUID(), admin), 404, "RESOURCE_NOT_FOUND");
        }

        @Test
        void statusReflectsEnrollment() throws Exception {
            var now = clock();
            var partial = seed(now.minusSeconds(30), now.plusSeconds(180), false, 2);
            var before = catalogPage(adminStatus(partial.id()), admin);
            assertEquals("PREPARING", before.required("registrationStatus").asString());
            assertEquals(2, before.required("expectedSections").asInt());
            assertEquals(0, before.required("receivedSections").asInt());
            assertTrue(before.required("lastErrorCode").isNull());
            try (var db = connection("enrollment", "runtime")) {
                db.setAutoCommit(false);
                storeSectionProjection(db, partial.id(), partial.section(), partial.course(), partial.open());
                db.commit();
            }
            var after = catalogPage(adminStatus(partial.id()), admin);
            assertEquals("PREPARING", after.required("registrationStatus").asString());
            assertEquals(before.required("registrationVersion"), after.required("registrationVersion"));
            assertEquals(1, after.required("receivedSections").asInt());
            var readToken = foundation.serviceToken("catalog", "enrollment.term.read");
            var direct = HTTP.send(HttpRequest.newBuilder(enrollmentOrigin.resolve(
                    "/internal/v1/terms/" + partial.id() + "/registration-status"))
                    .header("Authorization", "Bearer " + readToken).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, direct.statusCode(), direct.body());
            assertEquals("1", direct.headers().firstValue("X-Received-Sections").orElseThrow());
            enrollmentRead("/internal/v1/terms/" + partial.id() + "/registration-status", caller, 403);

            var overdue = seed(now.minusSeconds(120), now.minusSeconds(30), false);
            var blocked = catalogPage(adminStatus(overdue.id()), admin);
            assertEquals("PREPARING", blocked.required("registrationStatus").asString());
            assertEquals("TERM_NOT_READY", blocked.required("lastErrorCode").asString());

            var opening = seed(now.minusSeconds(30), now.plusSeconds(180), true);
            assertEquals(200, open(catalogOrigin, opening.id(), admin, UUID.randomUUID()).statusCode());
            assertNull(status("catalog", opening.id()));
            assertEquals("OPEN", catalogPage(adminStatus(opening.id()), admin).required("registrationStatus").asString());
            assertSectionLifecycle(opening, "TermRegistrationOpened.v1", "term-opened", "OPEN");

            var closing = seed(now.minusSeconds(120), now.minusSeconds(30), true);
            var response = lifecycle(catalogOrigin, closing.id(), admin, UUID.randomUUID(), "close");
            assertEquals(200, response.statusCode(), response.body());
            var state = catalogPage(adminStatus(closing.id()), admin);
            assertEquals("CLOSED", state.required("registrationStatus").asString());
            assertEquals(JSON.readTree(response.body()).required("closureId"), state.required("closureId"));
            Instant.parse(state.required("updatedAt").asString());
            assertSectionLifecycle(closing, "TermRegistrationClosed.v1", "term-closed", "CLOSED");
        }

        @Test
        void dependencyFailure503() throws Exception {
            var now = clock();
            var term = seed(now.minusSeconds(30), now.plusSeconds(120), true);
            try (var db = connection("enrollment", "migration"); var sql = db.createStatement()) {
                db.setAutoCommit(false);
                sql.execute("LOCK TABLE enrollment_terms IN ACCESS EXCLUSIVE MODE");
                try {
                    var response = catalogGet(adminStatus(term.id()), admin);
                    assertError(response, 503, "DEPENDENCY_UNAVAILABLE");
                    assertFalse(JSON.readTree(response.body()).has("registrationStatus"));
                } finally {
                    db.rollback();
                }
            }
            assertEquals("READY", catalogPage(adminStatus(term.id()), admin).required("registrationStatus").asString());
            assertError(catalogGet(adminStatus(UUID.randomUUID()), admin), 404, "RESOURCE_NOT_FOUND");
        }

        private void assertSectionLifecycle(Term term, String type, String route, String expected) throws Exception {
            var event = JSON.readTree(scalar("enrollment",
                    "SELECT payload::text FROM outbox_events WHERE aggregate_id=? AND event_type=?", term.id(), type).toString());
            publish(event, "university.enrollment." + route + ".v1");
            awaitCatalog(term.id(), expected);
            var sections = catalogPage("/api/v1/sections?termId=" + term.id(), admin).required("items");
            assertEquals(expected, sections.get(0).required("status").asString());
        }

        private static String adminStatus(UUID term) {
            return "/api/v1/admin/terms/" + term + "/registration-status";
        }

        private static JsonNode catalogPage(String path, String token) throws Exception {
            var response = catalogGet(path, token);
            assertEquals(200, response.statusCode(), response.body());
            return JSON.readTree(response.body());
        }

        private static HttpResponse<String> catalogGet(String path, String token) throws Exception {
            var request = HttpRequest.newBuilder(catalogOrigin.resolve(path)).timeout(Duration.ofSeconds(9))
                    .header("Authorization", "Bearer " + token).GET().build();
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        }

        private static List<String> ids(JsonNode page, String field) {
            return page.required("items").valueStream().map(item -> item.required(field).asString()).toList();
        }
    }

    private static Term seed(Instant open, Instant close, boolean ready) throws Exception {
        return seed(open, close, ready, 1);
    }

    private static Term seed(Instant open, Instant close, boolean ready, int expectedCount) throws Exception {
        UUID term = UUID.randomUUID(), section = UUID.randomUUID(), course = UUID.randomUUID(), fee = UUID.randomUUID();
        Instant due = close.plusSeconds(3600);
        var expected = new java.util.TreeMap<UUID, String>(java.util.Comparator.comparing(UUID::toString));
        expected.put(section, snapshotHash(term, section, course));
        for (int count = 1; count < expectedCount; count++) {
            UUID other = UUID.randomUUID();
            expected.put(other, snapshotHash(term, other, course));
        }
        String manifest = JSON.writeValueAsString(Map.of("termId", term, "manifestVersion", 1,
                "registrationOpenAt", open.toString(), "registrationCloseAt", close.toString(),
                "paymentDueAt", due.toString(), "expectedSections", expected.entrySet().stream().map(item ->
                        Map.of("sectionId", item.getKey(), "snapshotVersion", 2, "snapshotHash", item.getValue())).toList()));
        try (var db = connection("catalog", "runtime")) {
            db.setAutoCommit(false);
            storeCatalogDraft(db, term, course, open, close, due, expected.keySet());
            for (var item : expected.entrySet()) {
                update(db, """
                        UPDATE sections SET publication_status='PUBLISHED',version=2,snapshot_hash=?,published_at=?
                        WHERE section_id=?
                        """, item.getValue(), time(open.minusSeconds(60)), item.getKey());
            }
            update(db, """
                    UPDATE terms SET preparation_status='PREPARING',manifest_version=1,manifest_hash=?,
                        manifest_payload=CAST(? AS jsonb),version=2 WHERE term_id=?
                    """, hash(manifest), manifest, term);
            update(db, "UPDATE terms SET preparation_status='PREPARED',fee_policy_id=?,version=3 WHERE term_id=?", fee, term);
            db.commit();
        }
        try (var db = connection("enrollment", "runtime")) {
            db.setAutoCommit(false);
            update(db, """
                    INSERT INTO enrollment_terms (term_id,lifecycle_status,lifecycle_version,manifest_version,manifest_hash,
                        registration_open_at,registration_close_at,payment_due_at,fee_policy_id,unit_price_vnd,expected_section_count)
                    VALUES (?,'PREPARING',1,1,?,?,?,?,?,450000,?)
                    """, term, hash(manifest), time(open), time(close), time(due), fee, expectedCount);
            for (var item : expected.entrySet()) {
                update(db, "INSERT INTO term_manifest_sections VALUES (?,?,2,?)", term, item.getKey(), item.getValue());
            }
            if (ready) {
                for (UUID id : expected.keySet()) storeSectionProjection(db, term, id, course, open);
                update(db, """
                        UPDATE enrollment_terms SET lifecycle_status='READY',lifecycle_version=2,ready_at=? WHERE term_id=?
                        """, time(open.minusSeconds(30)), term);
            }
            db.commit();
        }
        return new Term(term, section, fee, open, close, due, course);
    }

    private static String snapshotHash(UUID term, UUID section, UUID course) throws Exception {
        return hash(JSON.writeValueAsString(Map.of("sectionId", section, "termId", term, "courseId", course,
                "sectionCode", section.toString(), "courseCode", course.toString(), "courseName", "Database",
                "credits", 3, "capacity", 40, "snapshotVersion", 2, "scheduleSlots",
                List.of(Map.of("dayOfWeek", 2, "startTime", "07:00:00", "endTime", "09:00:00")))));
    }

    private static void storeSectionProjection(Connection db, UUID term, UUID section, UUID course, Instant open)
            throws Exception {
        update(db, """
                INSERT INTO catalog_projection (section_id,term_id,course_id,section_code,course_code,course_name,
                    credits,capacity,snapshot_version,snapshot_hash,published_at)
                VALUES (?,?,?,?,?,'Database',3,40,2,?,?)
                """, section, term, course, section.toString(), course.toString(), snapshotHash(term, section, course),
                time(open.minusSeconds(60)));
        update(db, "INSERT INTO catalog_schedule_projection VALUES (?,0,2,time '07:00',time '09:00')", section);
        update(db, "INSERT INTO seat_ledger (section_id,capacity,used_seats) VALUES (?,40,0)", section);
    }

    private static UUID catalogDraft(Instant now, List<UUID> sections) throws Exception {
        UUID term = UUID.randomUUID();
        try (var db = connection("catalog", "runtime")) {
            db.setAutoCommit(false);
            storeCatalogDraft(db, term, UUID.randomUUID(), now, now.plusSeconds(120), now.plusSeconds(3600), sections);
            db.commit();
        }
        return term;
    }

    private static void storeCatalogDraft(Connection db, UUID term, UUID course, Instant open, Instant close, Instant due,
                                          Iterable<UUID> sections) throws Exception {
        update(db, """
                INSERT INTO terms (term_id,code,name,registration_open_at,registration_close_at,payment_due_at,
                    preparation_status,version) VALUES (?,?,'Term',?,?,?,'DRAFT',1)
                """, term, term.toString(), time(open), time(close), time(due));
        update(db, "INSERT INTO courses (course_id,code,name,default_credits,version) VALUES (?,?,'Database',3,1)",
                course, course.toString());
        for (UUID section : sections) {
            update(db, """
                    INSERT INTO sections (section_id,term_id,course_id,code,course_code_snapshot,course_name_snapshot,
                        credits,capacity,publication_status,version) VALUES (?,?,?,?,?,'Database',3,40,'DRAFT',1)
                    """, section, term, course, section.toString(), course.toString());
            update(db, """
                    INSERT INTO section_schedule_slots (slot_id,section_id,day_of_week,start_time,end_time)
                    VALUES (?,?,2,time '07:00',time '09:00')
                    """, UUID.randomUUID(), section);
        }
    }

    private static void awaitLockWaiter() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(750);
        do {
            if (Boolean.TRUE.equals(scalar("enrollment", "SELECT EXISTS (SELECT 1 FROM pg_locks WHERE NOT granted)"))) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail("Open did not wait for the enrollment term row lock");
    }

    private static void lockTerm(Connection db, UUID term) throws Exception {
        try (var sql = db.prepareStatement("SELECT term_id FROM enrollment_terms WHERE term_id=? FOR UPDATE")) {
            sql.setObject(1, term);
            sql.executeQuery().close();
        }
    }

    private static HttpResponse<String> open(URI origin, UUID term, String token, UUID trace) throws Exception {
        return lifecycle(origin, term, token, trace, "open");
    }

    private static HttpResponse<String> lifecycle(URI origin, UUID term, String token, UUID trace, String action) throws Exception {
        String prefix = origin.equals(catalogOrigin) ? "/api/v1/admin" : "/internal/v1";
        var request = HttpRequest.newBuilder(origin.resolve(prefix + "/terms/" + term + "/" + action))
                .timeout(Duration.ofSeconds(9)).header("Content-Type", "application/json")
                .header("X-Correlation-Id", trace.toString()).header("X-Actor-Issuer", "urn:spoofed")
                .header("X-Actor-Subject", "spoofed").POST(HttpRequest.BodyPublishers.ofString("{}"));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertError(HttpResponse<String> response, int status, String code) {
        assertEquals(status, response.statusCode(), response.body());
        assertEquals(code, JSON.readTree(response.body()).required("code").asString());
    }

    private static void assertAudit(String service, UUID term, UUID trace, String subject, String outcome, String reason)
            throws Exception {
        assertLifecycleAudit(service, term, trace, issuer, subject, "TERM_OPEN", outcome, reason);
    }

    private static void assertLifecycleAudit(String service, UUID term, UUID trace, String actorIssuer, String subject,
                                             String action, String outcome, String reason) throws Exception {
        try (var db = connection(service, "runtime"); var sql = db.prepareStatement("""
                SELECT actor_issuer,actor_subject,outcome,reason FROM audit_records
                WHERE resource_id=? AND correlation_id=? AND action=?
                """)) {
            sql.setObject(1, term);
            sql.setObject(2, trace);
            sql.setString(3, action);
            try (var row = sql.executeQuery()) {
                assertTrue(row.next(), "Missing audit for " + service);
                assertEquals(actorIssuer, row.getString(1));
                assertEquals(subject, row.getString(2));
                assertEquals(outcome, row.getString(3));
                assertEquals(reason, row.getString(4));
                assertFalse(row.next());
            }
        }
    }

    private static JsonNode lifecycleEvent(String kind, Term term) throws Exception {
        var event = (ObjectNode) JSON.readTree(Files.readAllBytes(ROOT.resolve("contracts/examples/term-registration-" + kind + "-v1.json")));
        event.put("eventId", UUID.randomUUID().toString());
        event.put("aggregateId", term.id().toString());
        boolean closed = kind.equals("closed");
        event.put("occurredAt", (closed ? term.close() : term.open()).toString());
        var data = (ObjectNode) event.required("data");
        data.put("termId", term.id().toString());
        data.put("registrationOpenAt", term.open().toString());
        data.put("registrationCloseAt", term.close().toString());
        data.put("paymentDueAt", term.due().toString());
        data.put("readyAt", term.open().minusSeconds(30).toString());
        data.put("openedAt", term.open().toString());
        data.put("feePolicyId", term.fee().toString());
        if (closed) data.put("closedAt", term.close().toString());
        return event;
    }

    private static void publish(JsonNode event, String route) throws Exception {
        try (var connection = broker.newConnection(); var channel = connection.createChannel()) {
            channel.confirmSelect();
            var props = new AMQP.BasicProperties.Builder().deliveryMode(2).contentType("application/json")
                    .contentEncoding("UTF-8").type(event.required("eventType").asString())
                    .messageId(event.required("eventId").asString())
                    .correlationId(event.required("correlationId").asString()).build();
            channel.basicPublish("sdu.domain.events.v1", route, props, JSON.writeValueAsBytes(event));
            channel.waitForConfirmsOrDie(5000);
        }
    }

    private static void awaitCatalog(UUID term, String expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        do {
            if (expected.equals(status("catalog", term))) return;
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        assertEquals(expected, status("catalog", term));
    }

    private static Instant clock() throws Exception {
        return ((java.sql.Timestamp) scalar("enrollment", "SELECT clock_timestamp()")).toInstant().truncatedTo(ChronoUnit.MICROS);
    }

    private static OffsetDateTime time(Instant value) {
        return value.atOffset(ZoneOffset.UTC);
    }

    private static Object status(String service, UUID term) throws Exception {
        return service.equals("catalog") ? scalar(service, "SELECT registration_status FROM terms WHERE term_id=?", term)
                : scalar(service, "SELECT lifecycle_status FROM enrollment_terms WHERE term_id=?", term);
    }

    private static long openedEvents(UUID term) throws Exception {
        return (Long) scalar("enrollment", "SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type='TermRegistrationOpened.v1'", term);
    }

    private static Object scalar(String service, String query, Object... args) throws Exception {
        try (var db = connection(service, "runtime"); var sql = db.prepareStatement(query)) {
            for (int index = 0; index < args.length; index++) sql.setObject(index + 1, args[index]);
            try (var row = sql.executeQuery()) {
                return row.next() ? row.getObject(1) : null;
            }
        }
    }

    private static void update(Connection db, String command, Object... args) throws Exception {
        try (var sql = db.prepareStatement(command)) {
            for (int index = 0; index < args.length; index++) sql.setObject(index + 1, args[index]);
            assertEquals(1, sql.executeUpdate());
        }
    }

    private static String hash(String body) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(new JsonCanonicalizer(body).getEncodedUTF8()));
    }

    private static String claim(String token, String name) {
        return JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1])).required(name).asString();
    }

    private static void rabbitCommand(String... args) throws Exception {
        var command = new java.util.ArrayList<>(List.of("rabbitmqctl", "-q"));
        command.addAll(List.of(args));
        assertEquals(0, rabbit.execInContainer(command.toArray(String[]::new)).getExitCode());
    }

    private static String database(String service) {
        return "jdbc:postgresql://%s:%d/%s_db".formatted(postgres.getHost(), postgres.getMappedPort(5432), service);
    }

    private static String secret(String service, String role) throws Exception {
        return Files.readString(directory.resolve("db/" + service + "_" + role));
    }

    private static Connection connection(String service, String role) throws Exception {
        return DriverManager.getConnection(database(service), service + "_" + role, secret(service, role));
    }

    private static Path jar(String service) {
        return ROOT.resolve("services/" + service + "/target/" + service + "-service-0.1.0-SNAPSHOT.jar");
    }

    private static URI availableOrigin() throws Exception {
        try (var socket = new ServerSocket(0)) {
            return URI.create("http://localhost:" + socket.getLocalPort());
        }
    }

    private static Process launch(String service, URI origin, Map<String, String> extra) throws Exception {
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-jar",
                jar(service).toString(), "--server.port=" + origin.getPort()).redirectErrorStream(true)
                .redirectOutput(directory.resolve(service + ".log").toFile());
        var env = command.environment();
        String prefix = "SDU_" + service.toUpperCase(java.util.Locale.ROOT) + "_";
        env.put(prefix + "JDBC_URL", database(service));
        env.put(prefix + "DB_PASSWORD_FILE", directory.resolve("db/" + service + "_runtime").toString());
        env.put(prefix + "ISSUER", issuer);
        env.put(prefix + "JWKS_URI", issuer + "/protocol/openid-connect/certs");
        env.put(prefix + "ISSUER_CA", directory.resolve("foundation/tls/issuer-ca.pem").toUri().toString());
        env.putAll(extra);
        return command.start();
    }

    private static void awaitHttp(Process app, URI origin, String service) throws Exception {
        var request = HttpRequest.newBuilder(origin.resolve("/actuator/health/liveness"))
                .timeout(Duration.ofSeconds(2)).build();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (app.isAlive() && System.nanoTime() < deadline) {
            try {
                if (HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) return;
            } catch (java.io.IOException notListening) {
                // The process may still be starting its HTTP server.
            }
            Thread.sleep(100);
        }
        fail(service + " did not start: " + Files.readString(directory.resolve(service + ".log")));
    }

    private static void stop(Process process) throws Exception {
        if (process == null) return;
        process.destroy();
        if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly();
    }

    private record Term(UUID id, UUID section, UUID fee, Instant open, Instant close, Instant due, UUID course) {}
}
