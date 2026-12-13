package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.erdtman.jcs.JsonCanonicalizer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.AnalyticsInboxIT.*;
import static vn.sdu.infrastructure.BillingInboxFixture.JSON;

class AnalyticsArchiveRecoveryIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final List<Source> OWNERS = List.of(
            new Source("student", "student-status-changed-v1", STUDENT),
            new Source("catalog", "section-published-v1", CoreRecoveryBroker.SECTION),
            new Source("enrollment", "term-registration-opened-v1", "university.enrollment.term-opened.v1"),
            new Source("billing", "invoice-issued-v1", "university.billing.invoice-issued.v1"),
            new Source("integration", "integration-status-changed-v1", "university.integration.status-changed.v1"));

    @TempDir Path directory;

    @Test
    void reconcilesFiveOwnedInventoriesAfterConfirmedBindingGapAndReplay() throws Exception {
        var db = new BillingSchemaDatabase(directory);
        var runtime = new AnalyticsRuntimeFixture(directory);
        try (var pg = db.postgres(); var broker = new CoreRecoveryBroker(directory.resolve("rabbit"))) {
            pg.start();
            broker.start();
            int port = pg.getMappedPort(5432);
            runtime.migrate(pg.getHost(), port);
            try (var analytics = db.connect(pg, "analytics_db", "analytics_migration");
                 var rabbit = broker.connect(); var channel = rabbit.createChannel()) {
                pg.copyFileToContainer(MountableFile.forHostPath(ROOT.resolve("docs/runbooks/analytics-archive-export.sql")),
                        "/tmp/analytics-archive-export.sql");
                pg.copyFileToContainer(MountableFile.forHostPath(ROOT.resolve("docs/runbooks/analytics-baseline-certify.sql")),
                        "/tmp/analytics-baseline-certify.sql");
                execute(analytics, """
                        INSERT INTO analytics_capture_authorization(mode, boundary, actor, audit_reference)
                        VALUES ('FRESH_BOOTSTRAP',clock_timestamp(),'it','fixture-new-deployment')
                        """);
                channel.queueUnbind(QUEUE, CoreRecoveryBroker.EXCHANGE, CoreRecoveryBroker.SECTION);
                for (var source : OWNERS) {
                    migrate(pg, source.owner());
                    var original = event(source.example());
                    try (var owner = db.connect(pg, source.owner() + "_db", source.owner() + "_migration")) {
                        var body = new JsonCanonicalizer(original.toString()).getEncodedUTF8();
                        storePending(owner, source, original, body);
                        broker.replay(channel, source.route(), properties(original), body);
                        execute(owner, "UPDATE outbox_events SET status='PUBLISHED',published_at=clock_timestamp()");
                    }
                }
                assertEquals(4, broker.ready(QUEUE));
                var process = runtime.launch(pg.getHost(), port, broker);
                try {
                    awaitCount(analytics, "inbox_events", 4);
                    execute(analytics, "INSERT INTO analytics_recovery_gap(reason_code) VALUES ('BINDINGS_MISMATCH')");
                    channel.queueBind(QUEUE, CoreRecoveryBroker.EXCHANGE, CoreRecoveryBroker.SECTION);
                    String boundary = OverduePaymentIT.scalar(analytics, "SELECT clock_timestamp()").toString();
                    for (var source : OWNERS) exportVerified(pg, source, boundary);
                    // Fixture supplies a current successful sample. The live sampling oracle is in AnalyticsOperationsIT.
                    sample(analytics);
                    assertNotEquals(0, certify(pg, boundary).getExitCode(), "Missing catalog receipt blocks certification");
                    assertEquals(1L, OverduePaymentIT.scalar(analytics,
                            "SELECT count(*) FROM analytics_recovery_gap WHERE repaired_by IS NULL"));
                    var source = OWNERS.get(1);
                    var original = event(source.example());
                    Path selection = Files.writeString(directory.resolve("replay-ids.txt"),
                            original.required("eventId").asString());
                    replay(broker, source, selection);
                    replay(broker, source, selection);
                    awaitCount(analytics, "inbox_events", 5);
                    awaitQueue(broker, 0);
                    sample(analytics);
                    var certification = certify(pg, boundary);
                    assertEquals(0, certification.getExitCode(), certification.getStderr());
                    assertEquals(5L, OverduePaymentIT.scalar(analytics, "SELECT count(*) FROM event_projection_heads"));
                    assertEquals(1L, OverduePaymentIT.scalar(analytics, "SELECT count(*) FROM analytics_baseline"));
                    assertEquals(0L, OverduePaymentIT.scalar(analytics,
                            "SELECT count(*) FROM analytics_recovery_gap WHERE repaired_by IS NULL"));
                    var integration = event("integration-status-changed-v1");
                    var stale = IntegrationProjectionIT.state(integration, 2, 1, "FAILED", "IDEMPOTENCY_CONFLICT");
                    var conflict = IntegrationProjectionIT.state(integration, 3, 1, "FAILED", "IDEMPOTENCY_CONFLICT");
                    conflict.put("eventId", integration.required("eventId").asString());
                    String route = OWNERS.getLast().route();
                    broker.replay(channel, route, properties(stale), JSON.writeValueAsBytes(stale));
                    broker.replay(channel, route, properties(conflict), JSON.writeValueAsBytes(conflict));
                    awaitCount(analytics, "inbox_events", 6);
                    awaitCount(analytics, "dead_messages", 1);
                    assertEquals("SUCCESS:3", OverduePaymentIT.scalar(analytics,
                            "SELECT sync_status||':'||status_version FROM integration_projection"));
                    assertEquals(0L, OverduePaymentIT.scalar(analytics,
                            "SELECT count(*) FROM alerts WHERE rule_code='INTEGRATION_FAILURE'"));
                } finally {
                    AnalyticsRuntimeFixture.stop(process);
                }
            }
        }
    }

    private void migrate(PostgreSQLContainer<?> pg, String owner) throws Exception {
        String module = "integration".equals(owner) ? "integrations/camel-esb" : "services/" + owner;
        Flyway.configure().dataSource("jdbc:postgresql://%s:%d/%s_db".formatted(pg.getHost(), pg.getMappedPort(5432), owner),
                        owner + "_migration", Files.readString(directory.resolve(owner + "_migration")))
                .locations("filesystem:" + ROOT.resolve(module + "/src/main/resources/db/migration")).load().migrate();
    }

    private static void storePending(Connection owner, Source source, ObjectNode event, byte[] body) throws Exception {
        try (var insert = owner.prepareStatement("""
                INSERT INTO outbox_events(event_id,event_type,aggregate_type,aggregate_id,aggregate_version,
                    routing_key,correlation_id,payload,payload_hash,occurred_at,status,next_attempt_at)
                VALUES (?,?,?,?,?,?,?,?::jsonb,?,?,'PENDING',clock_timestamp())
                """)) {
            insert.setObject(1, UUID.fromString(event.required("eventId").asString()));
            insert.setString(2, event.required("eventType").asString());
            insert.setString(3, event.required("aggregateType").asString());
            insert.setObject(4, UUID.fromString(event.required("aggregateId").asString()));
            insert.setLong(5, event.required("aggregateVersion").asLong());
            insert.setString(6, source.route());
            insert.setObject(7, UUID.fromString(event.required("correlationId").asString()));
            insert.setString(8, event.toString());
            insert.setString(9, java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(body)));
            insert.setObject(10, OffsetDateTime.parse(event.required("occurredAt").asString()));
            assertEquals(1, insert.executeUpdate());
        }
    }

    private void exportVerified(PostgreSQLContainer<?> pg, Source source, String boundary) throws Exception {
        var export = pg.execInContainer("psql", "-XqAt", "-U", source.owner() + "_migration", "-d",
                source.owner() + "_db", "-v", "boundary=" + boundary, "-f", "/tmp/analytics-archive-export.sql");
        assertEquals(0, export.getExitCode(), export.getStderr());
        Path inventory = Files.writeString(directory.resolve(source.owner() + ".jsonl"), export.getStdout());
        Path verified = directory.resolve(source.owner() + ".verified.csv");
        var process = archiveCommand("verify-archive", source.owner(), inventory.toString())
                .redirectOutput(verified.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        assertTrue(process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(0, process.exitValue());
        assertEquals(1, Files.readAllLines(verified).size());
        pg.copyFileToContainer(MountableFile.forHostPath(verified), "/tmp/" + verified.getFileName());
    }

    private void replay(CoreRecoveryBroker broker, Source source, Path selection) throws Exception {
        var command = archiveCommand("replay-archive", source.owner(),
                directory.resolve(source.owner() + ".jsonl").toString(), selection.toString());
        var env = broker.environment(source.owner());
        command.environment().putAll(env);
        command.environment().put("SDU_ARCHIVE_REPLAY_AMQP_USER", "sdu_" + source.owner());
        command.environment().put("SDU_ARCHIVE_REPLAY_AMQP_PASSWORD_FILE", env.get("SDU_CATALOG_RABBIT_PASSWORD_FILE"));
        var process = command.redirectErrorStream(true).start();
        assertTrue(process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS));
        String audit = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
        assertEquals(0, process.exitValue(), audit);
        assertEquals(Files.readString(selection), audit);
    }

    private static ProcessBuilder archiveCommand(String... arguments) {
        var command = new java.util.ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", ROOT.resolve("services/analytics/target/analytics-service-0.1.0-SNAPSHOT.jar").toString()));
        command.addAll(List.of(arguments));
        return new ProcessBuilder(command);
    }

    private static org.testcontainers.containers.Container.ExecResult certify(PostgreSQLContainer<?> pg, String boundary)
            throws Exception {
        return pg.execInContainer("sh", "-ec", """
                cd /tmp
                exec psql -XqAt -U analytics_migration -d analytics_db -v "boundary=$1" \
                  -v actor=it -v audit_reference=controlled-fixture-cut -v authority_audit=fixture-expected-heads \
                  -v archive_audit=fixture-archive-cut -v replay_audit=confirm-and-receipt \
                  -f analytics-baseline-certify.sql
                """, "certify", boundary);
    }

    private static void sample(Connection db) throws Exception {
        execute(db, """
                INSERT INTO analytics_operational_sample(observed_at,valid,ready_depth,unacked_depth,last_verified_empty_at)
                VALUES (clock_timestamp(),true,0,0,statement_timestamp())
                ON CONFLICT (singleton) DO UPDATE SET observed_at=excluded.observed_at
                """);
    }

    private static void execute(Connection db, String sql) throws Exception {
        try (var statement = db.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private record Source(String owner, String example, String route) {}
}
