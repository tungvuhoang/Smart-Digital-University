package vn.sdu.infrastructure;

import com.github.dockerjava.api.model.ExposedPort;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnalyticsSchemaIT {
    @TempDir
    Path secrets;

    @Test
    void startsAnalyticsWithPostgresAndRabbitMqInCompose() throws Exception {
        var compose = new FoundationCompose(Files.createDirectory(secrets.resolve("compose")));
        try (compose) {
            compose.upAnalytics();
        }
        assertTrue(compose.run(List.of("docker", "ps", "--all", "--quiet", "--filter",
                "label=com.docker.compose.project=" + compose.project())).isBlank(),
                "Closing the Analytics fixture must remove containers started with additional profiles");
    }

    @Test
    void migratesAndValidatesWithSeparateRuntimePrivileges() throws Exception {
        var database = new BillingSchemaDatabase(secrets);
        var migrations = Path.of(System.getProperty("sdu.repository.root"),
                "services/analytics/src/main/resources/db/migration");
        try (var postgres = database.postgres()) {
            postgres.start();
            String jdbc = "jdbc:postgresql://%s:%d/analytics_db".formatted(
                    postgres.getHost(), postgres.getMappedPort(5432));
            var flyway = flyway(jdbc, migrations);
            var batchOne = Flyway.configure().configuration(flyway.getConfiguration()).target("2").load();
            assertEquals(2, batchOne.migrate().migrationsExecuted);
            var snapshot = Flyway.configure().configuration(flyway.getConfiguration()).target("3").load();
            assertEquals(1, snapshot.migrate().migrationsExecuted);
            var paid = AnalyticsInboxIT.event("payment-recorded-v1");
            try (var runtime = database.connect(postgres, "analytics_db", "analytics_runtime")) {
                seedAcceptedHead(runtime, paid);
            }
            var finance = Flyway.configure().configuration(flyway.getConfiguration()).target("4").load();
            assertEquals(1, finance.migrate().migrationsExecuted);
            var integration = IntegrationProjectionIT.state(AnalyticsInboxIT.event("integration-status-changed-v1"),
                    4,1,"FAILED_NONRETRYABLE","INVOICE_ALREADY_POSTED");
            try (var runtime = database.connect(postgres, "analytics_db", "analytics_runtime")) {
                seedAcceptedHead(runtime, integration);
            }
            var integrationSchema = Flyway.configure().configuration(flyway.getConfiguration()).target("5").load();
            assertEquals(1, integrationSchema.migrate().migrationsExecuted);
            assertEquals(2, flyway.migrate().migrationsExecuted);
            flyway.validate();
            try (var runtime = database.connect(postgres, "analytics_db", "analytics_runtime");
                 var sql = runtime.createStatement()) {
                assertEquals(0L, OverduePaymentIT.scalar(runtime, "SELECT count(*) FROM analytics_baseline"));
                assertEquals("42501", assertThrows(SQLException.class,
                        () -> sql.execute("DELETE FROM analytics_baseline")).getSQLState());
                assertEquals("PAID:3", OverduePaymentIT.scalar(runtime,
                        "SELECT status||':'||aggregate_version FROM invoice_projection WHERE invoice_id=?::uuid",
                        paid.required("aggregateId").asString()));
                assertEquals("OPEN:CRITICAL:INVOICE_ALREADY_POSTED", OverduePaymentIT.scalar(runtime,"""
                        SELECT status||':'||severity||':'||(evidence->>'lastErrorCode')
                        FROM alerts WHERE rule_code='INTEGRATION_FAILURE'
                        """));
                var seeds = new LinkedHashMap<String, Long>();
                try (var rows = sql.executeQuery("SELECT rule_code, rule_version FROM alert_rules WHERE enabled")) {
                    while (rows.next()) {
                        seeds.put(rows.getString(1), rows.getLong(2));
                    }
                }
                assertEquals(Map.of("LOW_CREDITS", 1L, "OVERDUE_PAYMENT", 1L, "INTEGRATION_FAILURE", 1L), seeds);
                assertEquals("42501", assertThrows(SQLException.class,
                        () -> sql.execute("ALTER TABLE alert_rules ADD COLUMN forbidden integer")).getSQLState());
                assertEquals("42501", assertThrows(SQLException.class,
                        () -> sql.execute("UPDATE flyway_schema_history SET success=false")).getSQLState());
                assertEquals("42501", assertThrows(SQLException.class,
                        () -> sql.execute("DELETE FROM inbox_events")).getSQLState());
                sql.executeUpdate("""
                        INSERT INTO inbox_events(consumer_name,event_id,event_type,payload_hash,outcome)
                        VALUES ('sdu.analytics.events.v1','00000000-0000-4000-8000-000000000001',
                                'StudentStatusChanged.v1',repeat('a',64),'APPLIED')
                        """);
                assertEquals("23514", assertThrows(SQLException.class, () -> sql.executeUpdate("""
                        INSERT INTO inbox_events(consumer_name,event_id,event_type,payload_hash,outcome)
                        VALUES ('sdu.analytics.events.v1','00000000-0000-4000-8000-000000000002',
                                'StudentStatusChanged.v1',repeat('a',64),'INVALID')
                        """)).getSQLState());
            }
            postgres.getDockerClient().restartContainerCmd(postgres.getContainerId()).exec();
            var network = postgres.getDockerClient().inspectContainerCmd(postgres.getContainerId())
                    .exec().getNetworkSettings();
            String port = network.getPorts().getBindings().get(ExposedPort.tcp(5432))[0].getHostPortSpec();
            String restartedJdbc = "jdbc:postgresql://%s:%s/analytics_db".formatted(postgres.getHost(), port);
            String password = Files.readString(secrets.resolve("analytics_runtime"));
            for (int attempt = 0; ; attempt++) {
                try (var runtime = DriverManager.getConnection(restartedJdbc, "analytics_runtime", password);
                     var sql = runtime.createStatement();
                     var rows = sql.executeQuery("SELECT count(*) FROM inbox_events")) {
                    rows.next();
                    assertEquals(3, rows.getInt(1));
                    break;
                } catch (SQLException startup) {
                    if (attempt == 39) {
                        throw startup;
                    }
                    Thread.sleep(250);
                }
            }
            flyway = flyway(restartedJdbc, migrations);
            flyway.validate();
            assertEquals(0, flyway.migrate().migrationsExecuted);
            assertPackagedRuntimeReady(restartedJdbc);
        }
    }

    static void seedAcceptedHead(Connection db, tools.jackson.databind.node.ObjectNode event) throws Exception {
        var id = UUID.fromString(event.required("eventId").asString());
        var aggregate = UUID.fromString(event.required("aggregateId").asString());
        String type = event.required("aggregateType").asString();
        long version = event.required("aggregateVersion").asLong();
        String data = event.required("data").toString();
        String consumer = "sdu.analytics.events.v1";
        try (var receipt = db.prepareStatement("""
                INSERT INTO inbox_events(consumer_name,event_id,event_type,payload_hash,outcome)
                VALUES (?,?,?,?,'APPLIED')
                """); var fingerprint = db.prepareStatement("INSERT INTO inbox_fingerprints VALUES (?,?,?,?,?)");
             var head = db.prepareStatement("INSERT INTO event_projection_heads VALUES (?,?,?,?,?,?::jsonb)")) {
            receipt.setString(1,consumer);
            receipt.setObject(2,id);
            receipt.setString(3,event.required("eventType").asString());
            receipt.setString(4,canonicalHash(event.toString()));
            assertEquals(1,receipt.executeUpdate());
            for (var statement : java.util.List.of(fingerprint,head)) {
                statement.setString(1,consumer);
                statement.setString(2,type);
                statement.setObject(3,aggregate);
                statement.setLong(4,version);
            }
            fingerprint.setString(5,canonicalHash(data));
            assertEquals(1,fingerprint.executeUpdate());
            head.setObject(5,id);
            head.setString(6,data);
            assertEquals(1,head.executeUpdate());
        }
    }

    private static String canonicalHash(String json) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(new org.erdtman.jcs.JsonCanonicalizer(json).getEncodedUTF8()));
    }

    private Flyway flyway(String jdbc, Path migrations) throws Exception {
        return Flyway.configure().dataSource(jdbc, "analytics_migration",
                        Files.readString(secrets.resolve("analytics_migration")))
                .locations("filesystem:" + migrations).failOnMissingLocations(true)
                .validateMigrationNaming(true).cleanDisabled(true).load();
    }

    private void assertPackagedRuntimeReady(String jdbc) throws Exception {
        var jar = Path.of(System.getProperty("sdu.repository.root"),
                "services/analytics/target/analytics-service-0.1.0-SNAPSHOT.jar").normalize();
        assertTrue(Files.isRegularFile(jar), "Packaged Analytics archive must exist");
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        var log = secrets.resolve("analytics.log");
        var launcher = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx256m", "-jar", jar.toString(), "--server.port=" + port)
                .redirectErrorStream(true).redirectOutput(log.toFile());
        launcher.environment().put("SDU_ANALYTICS_JDBC_URL", jdbc);
        launcher.environment().put("SDU_ANALYTICS_DB_PASSWORD_FILE", secrets.resolve("analytics_runtime").toString());
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health/readiness"))
                .timeout(Duration.ofSeconds(2)).build();
        var process = launcher.start();
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build()) {
            var deadline = Instant.now().plusSeconds(40);
            while (process.isAlive() && Instant.now().isBefore(deadline)) {
                try {
                    if (http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) {
                        return;
                    }
                } catch (java.net.ConnectException starting) {
                    // The HTTP listener is not yet accepting connections.
                }
                Thread.sleep(100);
            }
            throw new AssertionError("Analytics runtime did not become ready. " + Files.readString(log));
        } finally {
            process.destroy();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        }
    }
}
