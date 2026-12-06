package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntegrationSchemaIT {
    private static final Path MODULE = Path.of(System.getProperty("sdu.repository.root"))
            .resolve("integrations/camel-esb").toAbsolutePath().normalize();
    private static final Path MIGRATIONS = MODULE.resolve("src/main/resources/db/migration");

    @TempDir
    Path directory;

    @Test
    void migratesAndStartsThePackagedCamelRuntimeWithItsOwnDatabase() throws Exception {
        var database = new BillingSchemaDatabase(directory);
        try (var postgres = database.postgres()) {
            postgres.start();
            String url = "jdbc:postgresql://%s:%d/integration_db".formatted(postgres.getHost(),
                    postgres.getMappedPort(5432));
            var flyway = Flyway.configure().dataSource(url, "integration_migration",
                            Files.readString(directory.resolve("integration_migration")))
                    .locations("filesystem:" + MIGRATIONS).failOnMissingLocations(true)
                    .validateMigrationNaming(true).load();
            assertEquals(1, flyway.migrate().migrationsExecuted);
            flyway.validate();
            assertEquals(0, flyway.migrate().migrationsExecuted);
            try (var runtime = database.connect(postgres, "integration_db", "integration_runtime");
                 var sql = runtime.createStatement()) {
                for (String table : new String[]{"target_state", "integration_tasks", "external_mappings",
                        "integration_audit", "dead_messages", "inbox_events", "outbox_events", "idempotency_requests"}) {
                    try (var rows = sql.executeQuery("SELECT count(*) FROM " + table)) {
                        assertTrue(rows.next());
                        assertEquals(0, rows.getInt(1));
                    }
                }
                UUID internal = UUID.randomUUID();
                sql.executeUpdate("""
                        INSERT INTO external_mappings(mapping_id, target_instance_id, entity_type, internal_id,
                           external_id, mapping_version, status, first_remote_attempt_at)
                        VALUES (gen_random_uuid(), 'moodle-demo', 'STUDENT', '%s', 42, 1, 'VERIFIED', clock_timestamp())
                        """.formatted(internal));
                assertEquals("23514", assertThrows(SQLException.class,
                        () -> sql.executeUpdate("UPDATE external_mappings SET external_id=43")).getSQLState());
                assertEquals("23505", assertThrows(SQLException.class, () -> sql.executeUpdate("""
                        INSERT INTO external_mappings(mapping_id, target_instance_id, entity_type, internal_id,
                           external_id, mapping_version, status)
                        VALUES (gen_random_uuid(), 'moodle-demo', 'STUDENT', gen_random_uuid(), 42, 1, 'VERIFIED')
                        """)).getSQLState());
                assertEquals("42501", assertThrows(SQLException.class,
                        () -> sql.executeUpdate("DELETE FROM external_mappings")).getSQLState());
            }
            assertCamelStarts(url);
        }
    }

    private void assertCamelStarts(String url) throws Exception {
        Path archive = MODULE.resolve("target/camel-esb-0.1.0-SNAPSHOT.jar");
        assertTrue(Files.isRegularFile(archive), "Packaged Camel ESB archive must exist");
        Path output = directory.resolve("camel.log");
        var launcher = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx256m", "-jar", archive.toString(), "--server.port=0")
                .redirectErrorStream(true).redirectOutput(output.toFile());
        launcher.environment().put("SDU_INTEGRATION_JDBC_URL", url);
        launcher.environment().put("SDU_INTEGRATION_DB_PASSWORD_FILE",
                directory.resolve("integration_runtime").toString());
        var process = launcher.start();
        try {
            var deadline = Instant.now().plus(Duration.ofSeconds(40));
            while (process.isAlive() && Instant.now().isBefore(deadline)) {
                String log = Files.readString(output);
                if (log.contains("Apache Camel") && log.contains("Started IntegrationApplication")) {
                    assertTrue(process.isAlive());
                    return;
                }
                Thread.sleep(100);
            }
            throw new AssertionError("Camel runtime startup failed\n" + Files.readString(output));
        } finally {
            process.destroy();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        }
    }
}
