package vn.sdu.infrastructure;

import com.rabbitmq.client.AMQP;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static vn.sdu.infrastructure.AnalyticsRuntimeFixture.stop;

class AnalyticsInboxIT {
    static final String QUEUE = "sdu.analytics.events.v1";
    static final String STUDENT = "university.student.status-changed.v1";
    static final Path ROOT = Path.of(System.getProperty("sdu.repository.root")).toAbsolutePath().normalize();
    static final JsonMapper JSON = new JsonMapper();

    @TempDir
    Path directory;

    @Test
    void receiptsAndFullDataHistoryDistinguishDuplicateStaleAndConflict() throws Exception {
        var db = new BillingSchemaDatabase(directory);
        var fixture = new AnalyticsRuntimeFixture(directory);
        try (var postgres = db.postgres(); var broker = new CoreRecoveryBroker(directory.resolve("rabbit"))) {
            postgres.start();
            fixture.migrate(postgres.getHost(), postgres.getMappedPort(5432));
            broker.start();
            var process = fixture.launch(postgres.getHost(), postgres.getMappedPort(5432), broker);
            try (var runtime = db.connect(postgres, "analytics_db", "analytics_runtime");
                 var producer = broker.connect(); var channel = producer.createChannel()) {
                var active = event("student-status-changed-v1");
                var latest = active.deepCopy().put("eventId", UUID.randomUUID().toString())
                        .put("aggregateVersion", 3);
                latest.withObject("/data").put("statusVersion", 3).put("status", "INACTIVE");
                var stale = active.deepCopy().put("eventId", UUID.randomUUID().toString())
                        .put("aggregateVersion", 2);
                stale.withObject("/data").put("statusVersion", 2);
                var conflict = stale.deepCopy().put("eventId", UUID.randomUUID().toString());
                conflict.withObject("/data").put("status", "INACTIVE");
                var idConflict = active.deepCopy().put("correlationId", UUID.randomUUID().toString());
                var equal = latest.deepCopy().put("eventId", UUID.randomUUID().toString());
                channel.confirmSelect();
                for (var item : new ObjectNode[]{active, active, latest, stale, conflict, idConflict, equal}) {
                    channel.basicPublish(CoreRecoveryBroker.EXCHANGE, STUDENT,
                            properties(item), JSON.writeValueAsBytes(item));
                }
                channel.waitForConfirmsOrDie(5000);
                awaitCount(runtime, "inbox_events", 4);
                awaitCount(runtime, "dead_messages", 2);
                awaitCount(runtime, "inbox_fingerprints", 3);
                try (var sql = runtime.createStatement(); var rows = sql.executeQuery("""
                        SELECT aggregate_version, event_data ->> 'status' FROM event_projection_heads
                        """)) {
                    assertTrue(rows.next());
                    assertEquals(3, rows.getLong(1));
                    assertEquals("INACTIVE", rows.getString(2));
                    assertFalse(rows.next());
                }
                try (var sql = runtime.createStatement(); var rows = sql.executeQuery("""
                        SELECT outcome,count(*) FROM inbox_events GROUP BY outcome ORDER BY outcome
                        """)) {
                    for (var expected : new String[]{"APPLIED", "IGNORED_EQUAL", "IGNORED_STALE"}) {
                        assertTrue(rows.next());
                        assertEquals(expected, rows.getString(1));
                        assertEquals(expected.equals("APPLIED") ? 2 : 1, rows.getInt(2));
                    }
                }
                assertEquals(0, broker.ready(QUEUE));
                Map<String, String> otherRoutes = new LinkedHashMap<>();
                otherRoutes.put("section-published-v1", "catalog.section-published");
                otherRoutes.put("term-registration-opened-v1", "enrollment.term-opened");
                otherRoutes.put("term-registration-closed-v1", "enrollment.term-closed");
                otherRoutes.put("enrollment-created-v1", "enrollment.created");
                otherRoutes.put("enrollment-cancelled-v1", "enrollment.cancelled");
                otherRoutes.put("invoice-issued-v1", "billing.invoice-issued");
                otherRoutes.put("payment-recorded-v1", "billing.payment-recorded");
                otherRoutes.put("integration-status-changed-v1", "integration.status-changed");
                for (var route : otherRoutes.entrySet()) {
                    var sample = event(route.getKey());
                    channel.basicPublish(CoreRecoveryBroker.EXCHANGE, "university." + route.getValue() + ".v1",
                            properties(sample), JSON.writeValueAsBytes(sample));
                }
                channel.waitForConfirmsOrDie(5000);
                awaitCount(runtime, "inbox_events", 12);
                awaitCount(runtime, "event_projection_heads", 6);
                channel.queueDelete("sdu.analytics.dlq.v1");
                var malformed = active.deepCopy().put("eventId", UUID.randomUUID().toString()).put("unknown", true);
                try (var owner = db.connect(postgres, "analytics_db", "analytics_migration");
                     var sql = owner.createStatement()) {
                    sql.execute("REVOKE INSERT ON dead_messages FROM analytics_runtime");
                    broker.replay(channel, STUDENT, properties(malformed), JSON.writeValueAsBytes(malformed));
                    awaitUnacknowledged(broker);
                    awaitCount(runtime, "dead_messages", 2);
                    sql.execute("GRANT INSERT ON dead_messages TO analytics_runtime");
                    awaitCount(runtime, "dead_messages", 3);
                    awaitQueue(broker, 0);

                    sql.execute("REVOKE CONNECT ON DATABASE analytics_db FROM analytics_runtime");
                    var newer = latest.deepCopy().put("eventId", UUID.randomUUID().toString()).put("aggregateVersion", 4);
                    newer.withObject("/data").put("statusVersion", 4);
                    broker.replay(channel, STUDENT, properties(newer), JSON.writeValueAsBytes(newer));
                    awaitUnacknowledged(broker);
                    awaitCount(runtime, "inbox_events", 12);
                    sql.execute("GRANT CONNECT ON DATABASE analytics_db TO analytics_runtime");
                    awaitCount(runtime, "inbox_events", 13);
                    awaitQueue(broker, 0);
                }
            } finally {
                stop(process);
            }
        }
    }

    @Test
    void recoversBeforeCommitAndAfterCommitBeforeAck() throws Exception {
        var db = new BillingSchemaDatabase(directory);
        var fixture = new AnalyticsRuntimeFixture(directory);
        try (var postgres = db.postgres(); var broker = new CoreRecoveryBroker(directory.resolve("rabbit"))) {
            postgres.start();
            int pgPort = postgres.getMappedPort(5432);
            String host = postgres.getHost();
            fixture.migrate(host, pgPort);
            broker.start();
            var sample = event("student-status-changed-v1");
            try (var owner = db.connect(postgres, "analytics_db", "analytics_migration");
                 var runtime = db.connect(postgres, "analytics_db", "analytics_runtime");
                 var producer = broker.connect(); var channel = producer.createChannel();
                 var sql = owner.createStatement()) {
                sql.execute("""
                        CREATE FUNCTION hold_projection() RETURNS trigger LANGUAGE plpgsql AS $$
                        BEGIN PERFORM pg_advisory_xact_lock(77076); RETURN NEW; END
                        $$;
                        CREATE TRIGGER hold_projection BEFORE INSERT ON event_projection_heads
                            FOR EACH ROW EXECUTE FUNCTION hold_projection();
                        SELECT pg_advisory_lock(77076)
                        """);
                var beforeCommit = fixture.launch(host, pgPort, broker);
                try {
                    broker.replay(channel, STUDENT, properties(sample), JSON.writeValueAsBytes(sample));
                    long deadline = System.nanoTime() + Duration.ofSeconds(25).toNanos();
                    boolean blocked;
                    do {
                        try (var runtimeSql = runtime.createStatement(); var rows = runtimeSql.executeQuery("""
                                SELECT EXISTS (SELECT FROM pg_stat_activity
                                    WHERE usename='analytics_runtime' AND wait_event='advisory')
                                """)) {
                            rows.next();
                            blocked = rows.getBoolean(1);
                        }
                        if (!blocked) {
                            Thread.sleep(40);
                        }
                    } while (!blocked && System.nanoTime() < deadline);
                    assertTrue(blocked, "Consumer must reach the head write before it is killed");
                    awaitCount(runtime, "inbox_events", 0);
                    awaitCount(runtime, "inbox_fingerprints", 0);
                    assertEquals(0, broker.ready(QUEUE));
                } finally {
                    assertTrue(beforeCommit.destroyForcibly().waitFor(5, TimeUnit.SECONDS));
                    sql.execute("SELECT pg_advisory_unlock(77076)");
                }
                String rabbitHost = broker.environment("analytics").get("SDU_RABBIT_HOST");
                int rabbitPort = Integer.parseInt(broker.environment("analytics").get("SDU_RABBIT_PORT"));
                try (var barrier = new AnalyticsAckBarrier(rabbitHost, rabbitPort)) {
                    var afterCommit = fixture.launch(host, pgPort, broker,
                            Map.of("SDU_RABBIT_HOST", "127.0.0.1", "SDU_RABBIT_PORT", String.valueOf(barrier.port())));
                    try {
                        barrier.awaitAck();
                        awaitCount(runtime, "inbox_events", 1);
                        awaitCount(runtime, "inbox_fingerprints", 1);
                        awaitCount(runtime, "event_projection_heads", 1);
                        assertEquals(1, broker.depth(QUEUE));
                        assertEquals(0, broker.ready(QUEUE));
                    } finally {
                        assertTrue(afterCommit.destroyForcibly().waitFor(5, TimeUnit.SECONDS));
                    }
                }
                var recovered = fixture.launch(host, pgPort, broker);
                try {
                    awaitQueue(broker, 0);
                    awaitCount(runtime, "inbox_events", 1);
                    awaitCount(runtime, "event_projection_heads", 1);
                } finally {
                    stop(recovered);
                }
            }
        }
    }

    @Test
    void concurrentDeliveriesShareTheOriginalReceipt() throws Exception {
        var db = new BillingSchemaDatabase(directory);
        var fixture = new AnalyticsRuntimeFixture(directory);
        try (var postgres = db.postgres(); var broker = new CoreRecoveryBroker(directory.resolve("rabbit"))) {
            postgres.start();
            int pgPort = postgres.getMappedPort(5432);
            String host = postgres.getHost();
            fixture.migrate(host, pgPort);
            broker.start();
            var first = fixture.launch(host, pgPort, broker);
            var second = fixture.launch(host, pgPort, broker);
            try (var runtime = db.connect(postgres, "analytics_db", "analytics_runtime");
                 var owner = db.connect(postgres, "analytics_db", "analytics_migration");
                 var sql = owner.createStatement();
                 var producer = broker.connect(); var channel = producer.createChannel()) {
                long deadline = System.nanoTime() + Duration.ofSeconds(25).toNanos();
                while (channel.queueDeclarePassive(QUEUE).getConsumerCount() != 2 && System.nanoTime() < deadline) {
                    Thread.sleep(100);
                }
                assertEquals(2, channel.queueDeclarePassive(QUEUE).getConsumerCount());
                var sample = event("student-status-changed-v1");
                String lock = QUEUE + ":event:" + sample.required("eventId").asString();
                try (var gate = owner.prepareStatement("SELECT pg_advisory_lock(hashtextextended(?,0))")) {
                    gate.setString(1, lock);
                    gate.execute();
                }
                byte[] body = JSON.writeValueAsBytes(sample);
                byte[] equivalent = sample.toPrettyString().replace("\"aggregateVersion\" : 1",
                        "\"aggregateVersion\" : 1.0").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                broker.replay(channel, STUDENT, properties(sample), body);
                broker.replay(channel, STUDENT, properties(sample), equivalent);
                awaitQueue(broker, 2);
                assertEquals(0, broker.ready(QUEUE));
                awaitCount(runtime, "inbox_events", 0);
                sql.execute("SELECT pg_advisory_unlock_all()");
                awaitCount(runtime, "inbox_events", 1);
                awaitQueue(broker, 0);
                awaitCount(runtime, "inbox_fingerprints", 1);
                awaitCount(runtime, "event_projection_heads", 1);
                awaitCount(runtime, "dead_messages", 0);
            } finally {
                stop(first);
                stop(second);
            }
        }
    }

    static void awaitUnacknowledged(CoreRecoveryBroker broker) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        do {
            if (broker.depth(QUEUE) == 1 && broker.ready(QUEUE) == 0) {
                return;
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Analytics did not retain one unacknowledged delivery");
    }

    static void awaitQueue(CoreRecoveryBroker broker, int expected) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        int actual;
        do {
            actual = broker.depth(QUEUE);
            if (actual == expected) {
                return;
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        assertEquals(expected, actual, "Analytics queue depth");
    }

    static ObjectNode event(String fixture) throws Exception {
        return (ObjectNode) JSON.readTree(Files.readString(ROOT.resolve("contracts/examples/" + fixture + ".json")));
    }

    static AMQP.BasicProperties properties(ObjectNode event) {
        return new AMQP.BasicProperties.Builder().contentType("application/json").contentEncoding("UTF-8")
                .deliveryMode(2).type(event.required("eventType").asString())
                .messageId(event.required("eventId").asString())
                .correlationId(event.required("correlationId").asString()).build();
    }

    static void awaitCount(Connection runtime, String table, int expected) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        int actual;
        try (var sql = runtime.createStatement()) {
            do {
                try (var rows = sql.executeQuery("SELECT count(*) FROM " + table)) {
                    rows.next();
                    actual = rows.getInt(1);
                }
                if (actual == expected) {
                    return;
                }
                Thread.sleep(100);
            } while (System.nanoTime() < deadline);
        }
        assertEquals(expected, actual, table);
    }

}
