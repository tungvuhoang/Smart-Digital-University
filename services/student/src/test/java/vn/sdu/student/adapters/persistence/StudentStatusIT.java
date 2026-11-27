package vn.sdu.student.adapters.persistence;

import java.security.MessageDigest;
import java.text.MessageFormat;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.erdtman.jcs.JsonCanonicalizer;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.CannotCreateTransactionException;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.student.adapters.seed.StudentSeedCommand;
import vn.sdu.student.application.StudentSeed;
import vn.sdu.student.application.StudentSeed.Actor;
import vn.sdu.student.application.StudentSeed.Profile;
import vn.sdu.student.domain.Student.Status;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudentStatusIT extends StudentPostgresFixture {
    private static final Actor ACTOR = new Actor("https://operations.example", "student-fixture-loader");
    private static final String ISSUER = "https://identity.example/realms/sdu";

    @Test
    void seedTwiceNoDuplicate() {
        var profile = profile();
        var correlation = UUID.randomUUID();
        assertTrue(seed().apply(profile, correlation));
        assertFalse(seed().apply(profile, UUID.randomUUID()));
        assertState(profile.id(), Status.ACTIVE, 1, 1);
        assertNull(runtime.queryForObject("""
                SELECT previous_status FROM student_status_history WHERE student_id = ?
                """, String.class, profile.id()));
        assertAudit(profile.id(), correlation, "STUDENT_CREATED", "SUCCESS", null);
        assertEquals(1L, runtime.queryForObject("""
                SELECT count(*) FROM audit_records WHERE resource_id = ?
                """, Long.class, profile.id()));
    }

    @Test
    void statusChangeOneEvent() throws Exception {
        var profile = profile();
        seed().apply(profile, UUID.randomUUID());
        var correlation = UUID.randomUUID();
        assertTrue(seed().apply(inactive(profile), correlation));
        assertState(profile.id(), Status.INACTIVE, 2, 2);
        var event = runtime.queryForObject("""
                SELECT event_id, payload::text AS body, payload_hash, occurred_at, routing_key, status
                FROM outbox_events WHERE aggregate_id = ? AND aggregate_version = 2
                """, (row, index) -> new Event(row.getObject("event_id", UUID.class), row.getString("body"),
                row.getString("payload_hash"), row.getObject("occurred_at", OffsetDateTime.class),
                row.getString("routing_key"), row.getString("status")), profile.id());
        assertNotNull(event);
        var body = new JsonMapper().readTree(event.body());
        assertEquals(10, body.size());
        assertEquals(event.id().toString(), body.required("eventId").asString());
        assertEquals("StudentStatusChanged.v1", body.required("eventType").asString());
        assertEquals("Student", body.required("aggregateType").asString());
        assertEquals("student-service", body.required("producer").asString());
        assertEquals(profile.id().toString(), body.required("aggregateId").asString());
        assertEquals(correlation.toString(), body.required("correlationId").asString());
        assertTrue(body.required("causationId").isNull());
        assertEquals(event.at().toInstant(), java.time.Instant.parse(body.required("occurredAt").asString()));
        assertEquals(2, body.required("aggregateVersion").asLong());
        var data = body.required("data");
        assertEquals(3, data.size());
        assertEquals(profile.id().toString(), data.required("studentId").asString());
        assertEquals("INACTIVE", data.required("status").asString());
        assertEquals(2, data.required("statusVersion").asLong());
        var canonical = new JsonCanonicalizer(event.body()).getEncodedUTF8();
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical)), event.hash());
        assertEquals("university.student.status-changed.v1", event.routingKey());
        assertEquals("PENDING", event.status());
        assertEquals("ACTIVE", runtime.queryForObject("""
                SELECT previous_status FROM student_status_history WHERE student_id = ? AND status_version = 2
                """, String.class, profile.id()));
        assertAudit(profile.id(), correlation, "STUDENT_STATUS_CHANGED", "SUCCESS", null);
    }

    @Test
    void outboxFailureRollsBackHistoryAndStatus() {
        var profile = profile();
        seed().apply(profile, UUID.randomUUID());
        var correlation = UUID.randomUUID();
        rejectCorrelation("outbox_events", "outbox_failure_fixture", correlation);
        assertThrows(DataAccessException.class, () -> seed().apply(inactive(profile), correlation));
        assertState(profile.id(), Status.ACTIVE, 1, 1);
        assertNoAudit(correlation);
    }

    @Test
    void auditFailureRollsBackCreationAndStatus() {
        var profile = profile();
        var existing = profile();
        seed().apply(existing, UUID.randomUUID());
        var correlation = UUID.randomUUID();
        rejectCorrelation("audit_records", "audit_failure_fixture", correlation);
        assertThrows(DataAccessException.class, () -> seed().apply(profile, correlation));
        assertThrows(DataAccessException.class, () -> seed().apply(inactive(existing), correlation));
        assertTrue(new StudentRepository(runtime).findById(profile.id()).isEmpty());
        assertEquals(0L, count("student_status_history", "student_id", profile.id()));
        assertEquals(0L, count("outbox_events", "aggregate_id", profile.id()));
        assertState(existing.id(), Status.ACTIVE, 1, 1);
        assertNoAudit(correlation);
    }

    @Test
    void identityRejectionHasSeparateDurableAudit() {
        var profile = profile();
        seed().apply(profile, UUID.randomUUID());
        var correlation = UUID.randomUUID();
        var conflicting = new Profile(profile.id(), ISSUER, UUID.randomUUID().toString(), profile.code(),
                profile.fullName(), profile.email(), Status.INACTIVE);
        assertThrows(StudentSeed.Rejected.class, () -> seed().apply(conflicting, correlation));
        assertState(profile.id(), Status.ACTIVE, 1, 1);
        assertAudit(profile.id(), correlation, "STUDENT_SEED", "REJECTED", "IDENTITY_CONFLICT");
    }

    @Test
    void unavailableDatabaseLogsRedactedOperationalError() {
        var configured = (DriverManagerDataSource) runtime.getDataSource();
        var syntheticPassword = "synthetic-test-secret-unavailable";
        var unavailable = new DriverManagerDataSource(configured.getUrl(), "student_runtime", syntheticPassword);
        var seed = new StudentSeed(new StudentRepository(new JdbcTemplate(unavailable)),
                new JdbcTransactionManager(unavailable), ACTOR);
        var correlation = UUID.randomUUID();
        var profile = profile();
        var records = new ArrayList<LogRecord>();
        var logger = Logger.getLogger(StudentSeed.class.getName());
        var collector = new Handler() {
            @Override public void publish(LogRecord record) { records.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        logger.addHandler(collector);
        try {
            assertThrows(CannotCreateTransactionException.class, () -> seed.apply(profile, correlation));
        } finally {
            logger.removeHandler(collector);
        }
        assertEquals(1, records.size());
        var record = records.getFirst();
        var message = MessageFormat.format(record.getMessage(), record.getParameters());
        assertTrue(message.contains(correlation.toString()));
        assertTrue(message.contains("SEED_TRANSACTION_FAILED"));
        assertFalse(message.contains(syntheticPassword));
        assertFalse(message.contains(profile.email()));
        assertNull(record.getThrown());
        assertNoAudit(correlation);
    }

    @Test
    void concurrentSeedOnlyCreatesOnce() throws Exception {
        var profile = profile();
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> start.await(5, SECONDS) && seed().apply(profile, UUID.randomUUID()));
            var second = executor.submit(() -> start.await(5, SECONDS) && seed().apply(profile, UUID.randomUUID()));
            start.countDown();
            assertTrue(first.get(10, SECONDS) ^ second.get(10, SECONDS));
        }
        assertState(profile.id(), Status.ACTIVE, 1, 1);
    }

    @Test
    void realmSeedUsesStableIds() throws Exception {
        var command = new StudentSeedCommand(seed(), ISSUER);
        var manifest = ROOT.resolve("infra/keycloak/sdu-realm.json");
        assertEquals(101, command.load(manifest, UUID.randomUUID()));
        assertEquals(0, command.load(manifest, UUID.randomUUID()));
        var student = new StudentRepository(runtime)
                .findByIdentity(ISSUER, "11000000-0000-4000-8000-000000000001").orElseThrow();
        assertEquals(UUID.fromString("12000000-0000-4000-8000-000000000001"), student.id());
        assertState(student.id(), Status.ACTIVE, 1, 1);
        assertState(UUID.fromString("12000000-0000-4000-8000-000000000101"), Status.INACTIVE, 1, 1);
    }

    private static StudentSeed seed() {
        return new StudentSeed(new StudentRepository(runtime), new JdbcTransactionManager(runtime.getDataSource()), ACTOR);
    }

    private static Profile profile() {
        var id = UUID.randomUUID();
        return new Profile(id, ISSUER, UUID.randomUUID().toString(), id.toString(),
                "Fixture Student", "fixture@example.test", Status.ACTIVE);
    }

    private static Profile inactive(Profile profile) {
        return new Profile(profile.id(), profile.issuer(), profile.subject(), profile.code(),
                profile.fullName(), profile.email(), Status.INACTIVE);
    }

    private static void assertState(UUID id, Status status, long version, long events) {
        var actual = new StudentRepository(runtime).findById(id).orElseThrow();
        assertEquals(status, actual.status());
        assertEquals(version, actual.version());
        assertEquals(events, count("student_status_history", "student_id", id));
        assertEquals(events, count("outbox_events", "aggregate_id", id));
    }

    private static long count(String table, String column, UUID id) {
        return runtime.queryForObject("SELECT count(*) FROM " + table + " WHERE " + column + " = ?", Long.class, id);
    }

    private static void rejectCorrelation(String table, String constraint, UUID correlation) {
        owner.execute("ALTER TABLE " + table + " ADD CONSTRAINT " + constraint
                + " CHECK (correlation_id <> '" + correlation + "')");
    }

    private static void assertNoAudit(UUID correlation) {
        assertEquals(0L, count("audit_records", "correlation_id", correlation));
    }

    private static void assertAudit(UUID id, UUID correlation, String action, String outcome, String reason) {
        var row = runtime.queryForMap("""
                SELECT actor_issuer, actor_subject, action, outcome, reason, created_at FROM audit_records
                WHERE resource_id = ? AND correlation_id = ?
                """, id, correlation);
        assertEquals(ACTOR.issuer(), row.get("actor_issuer"));
        assertEquals(ACTOR.subject(), row.get("actor_subject"));
        assertEquals(action, row.get("action"));
        assertEquals(outcome, row.get("outcome"));
        assertEquals(reason, row.get("reason"));
        assertNotNull(row.get("created_at"));
    }

    private record Event(UUID id, String body, String hash, OffsetDateTime at, String routingKey, String status) {}
}
