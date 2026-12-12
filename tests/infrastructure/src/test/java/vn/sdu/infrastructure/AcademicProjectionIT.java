package vn.sdu.infrastructure;

import com.rabbitmq.client.Channel;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.erdtman.jcs.JsonCanonicalizer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static vn.sdu.infrastructure.AnalyticsInboxIT.JSON;
import static vn.sdu.infrastructure.AnalyticsInboxIT.awaitCount;
import static vn.sdu.infrastructure.AnalyticsInboxIT.event;
import static vn.sdu.infrastructure.AnalyticsInboxIT.properties;
import static vn.sdu.infrastructure.AnalyticsRuntimeFixture.stop;

class AcademicProjectionIT {
    private static final String CREATE = "enrollment.created";
    private static final String CANCEL = "enrollment.cancelled";
    private static final String OPEN = "enrollment.term-opened";
    private static final String CLOSE = "enrollment.term-closed";
    private static final String SECTION = "catalog.section-published";

    @TempDir
    Path directory;

    @Test
    void retainsIndependentRegistrationHeadsAndClosedEvidenceAcrossRestart() throws Exception {
        var fixture = new AnalyticsRuntimeFixture(directory);
        var db = new BillingSchemaDatabase(directory);
        try (var postgres = db.postgres(); var broker = new CoreRecoveryBroker(directory.resolve("rabbit"))) {
            postgres.start();
            var host = postgres.getHost();
            int port = postgres.getMappedPort(5432);
            fixture.migrate(host, port);
            broker.start();
            try (var runtime = db.connect(postgres, "analytics_db", "analytics_runtime");
                 var producer = broker.connect(); var channel = producer.createChannel()) {
                var create = event("enrollment-created-v1");
                var cancel = event("enrollment-cancelled-v1");
                var reopen = replayWithNewId(create);
                String newRegistration = UUID.randomUUID().toString();
                reopen.put("aggregateId", newRegistration).put("occurredAt", "2026-12-04T03:00:00Z");
                reopen.withObject("/data").put("registrationId", newRegistration)
                        .put("registeredAt", "2026-12-04T03:00:00Z").put("enrollmentPairVersion", 3);
                var section = event("section-published-v1");
                var student = event("student-status-changed-v1");
                var closed = event("term-registration-closed-v1");
                var opened = event("term-registration-opened-v1");
                var process = fixture.launch(host, port, broker);
                try {
                    send(broker, channel, CANCEL, cancel);
                    awaitCount(runtime, "inbox_events", 1);
                    assertEquals(1, number(runtime, "SELECT count(*) FROM registration_projection WHERE status='CANCELLED'"));
                    assertEquals(0, number(runtime, "SELECT count(*) FROM term_projection"));
                    send(broker, channel, CREATE, create);
                    send(broker, channel, CREATE, reopen);
                    send(broker, channel, CREATE, reopen);
                    send(broker, channel, "student.status-changed", student);
                    send(broker, channel, SECTION, section);
                    send(broker, channel, CLOSE, closed);
                    send(broker, channel, OPEN, opened);
                    awaitCount(runtime, "inbox_events", 7);

                    var changed = replayWithNewId(section);
                    changed.put("aggregateVersion", section.required("aggregateVersion").asLong() + 1);
                    var snapshot = changed.withObject("/data");
                    snapshot.put("snapshotVersion", changed.required("aggregateVersion").asLong());
                    snapshot.put("capacity", snapshot.required("capacity").asInt() + 1);
                    var hashed = snapshot.deepCopy();
                    hashed.remove(List.of("snapshotHash", "publishedAt"));
                    snapshot.put("snapshotHash", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                            new JsonCanonicalizer(JSON.writeValueAsString(hashed)).getEncodedUTF8())));
                    send(broker, channel, SECTION, changed);
                    var knownStaleConflict = replayWithNewId(create);
                    knownStaleConflict.withObject("/data").put("credits", create.required("data").required("credits").asInt() + 1);
                    send(broker, channel, CREATE, knownStaleConflict);
                    awaitCount(runtime, "dead_messages", 2);
                    assertEquals(7, number(runtime, "SELECT count(*) FROM inbox_events"));
                    assertEquals(2, number(runtime, "SELECT count(*) FROM inbox_events WHERE outcome='IGNORED_STALE'"));
                    assertEquals(1, number(runtime, "SELECT count(*) FROM student_projection WHERE status='ACTIVE'"));
                    assertEquals(section.required("data").required("capacity").asInt(),
                            number(runtime, "SELECT capacity FROM section_projection"));
                    assertAcademicState(runtime, create, cancel, reopen, closed);
                } finally {
                    stop(process);
                }
                var restarted = fixture.launch(host, port, broker);
                try {
                    send(broker, channel, CANCEL, replayWithNewId(cancel));
                    send(broker, channel, CREATE, replayWithNewId(reopen));
                    awaitCount(runtime, "inbox_events", 9);
                    assertAcademicState(runtime, create, cancel, reopen, closed);
                } finally {
                    stop(restarted);
                }
            }
        }
    }

    @Test
    void rollsBackReceiptAndClosureWhenDurableWakeupFails() throws Exception {
        var fixture = new AnalyticsRuntimeFixture(directory);
        var db = new BillingSchemaDatabase(directory);
        try (var postgres = db.postgres(); var broker = new CoreRecoveryBroker(directory.resolve("rabbit"))) {
            postgres.start();
            var host = postgres.getHost();
            int port = postgres.getMappedPort(5432);
            fixture.migrate(host, port);
            broker.start();
            var process = fixture.launch(host, port, broker);
            try (var owner = db.connect(postgres, "analytics_db", "analytics_migration");
                 var runtime = db.connect(postgres, "analytics_db", "analytics_runtime");
                 var producer = broker.connect(); var channel = producer.createChannel();
                 var sql = owner.createStatement()) {
                sql.execute("REVOKE INSERT ON snapshot_work FROM analytics_runtime");
                send(broker, channel, CLOSE, event("term-registration-closed-v1"));
                AnalyticsInboxIT.awaitUnacknowledged(broker);
                for (String table : List.of("inbox_events", "inbox_fingerprints", "event_projection_heads",
                        "term_projection", "term_closures", "snapshot_work")) {
                    assertEquals(0, number(runtime, "SELECT count(*) FROM " + table), table);
                }
                sql.execute("GRANT INSERT ON snapshot_work TO analytics_runtime");
                awaitCount(runtime, "inbox_events", 1);
                assertEquals(1, number(runtime, "SELECT count(*) FROM snapshot_work"));
                assertEquals(1, number(runtime, "SELECT count(*) FROM term_closures"));
                AnalyticsInboxIT.awaitQueue(broker, 0);
            } finally {
                stop(process);
            }
        }
    }

    private static void assertAcademicState(Connection runtime, ObjectNode create, ObjectNode cancel,
                                            ObjectNode reopen, ObjectNode closed) throws Exception {
        try (var query = runtime.prepareStatement("""
                SELECT status, aggregate_version FROM registration_projection WHERE registration_id=?
                """)) {
            query.setObject(1, UUID.fromString(cancel.required("aggregateId").asString()));
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("CANCELLED", rows.getString(1));
                assertEquals(2, rows.getLong(2));
            }
            query.setObject(1, UUID.fromString(reopen.required("aggregateId").asString()));
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("ACTIVE", rows.getString(1));
                assertEquals(1, rows.getLong(2));
            }
        }
        assertEquals(2, number(runtime, "SELECT count(*) FROM registration_projection"));
        assertEquals(create.required("data").required("credits").asInt(),
                number(runtime, "SELECT sum(credits) FROM registration_projection WHERE status='ACTIVE'"));
        try (var sql = runtime.createStatement(); var rows = sql.executeQuery("""
                SELECT lifecycle_status, aggregate_version, expected_registration_count, expected_snapshot_hash,
                       c.closure_id::text, c.closed_at
                FROM term_projection t JOIN term_closures c ON t.term_id=c.term_id
                JOIN snapshot_work w ON w.closure_id=c.closure_id
                """)) {
            assertTrue(rows.next());
            assertEquals("CLOSED", rows.getString(1));
            assertEquals(closed.required("aggregateVersion").asLong(), rows.getLong(2));
            assertEquals(closed.required("data").required("registrationCount").asLong(), rows.getLong(3));
            assertEquals(closed.required("data").required("snapshotHash").asString(), rows.getString(4));
            assertEquals(closed.required("data").required("closureId").asString(), rows.getString(5));
            assertEquals(java.time.Instant.parse(closed.required("data").required("closedAt").asString()),
                    rows.getObject(6, java.time.OffsetDateTime.class).toInstant());
            assertFalse(rows.next());
        }
        assertEquals(0, number(runtime, "SELECT count(*) FROM final_term_registrations"));
    }

    private static long number(Connection runtime, String query) throws Exception {
        try (var sql = runtime.createStatement(); var rows = sql.executeQuery(query)) {
            assertTrue(rows.next());
            return rows.getLong(1);
        }
    }

    private static ObjectNode replayWithNewId(ObjectNode fixture) {
        return fixture.deepCopy().put("eventId", UUID.randomUUID().toString());
    }

    private static void send(CoreRecoveryBroker broker, Channel channel, String route, ObjectNode event) throws Exception {
        broker.replay(channel, "university." + route + ".v1", properties(event), JSON.writeValueAsBytes(event));
    }
}
