package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;

final class AnalyticsRuntimeFixture {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root")).toAbsolutePath().normalize();
    private final Path directory;

    AnalyticsRuntimeFixture(Path directory) {
        this.directory = directory;
    }

    void migrate(String host, int port) throws Exception {
        var flyway = Flyway.configure().dataSource(jdbc(host, port), "analytics_migration",
                        Files.readString(directory.resolve("analytics_migration")))
                .locations("filesystem:" + ROOT.resolve("services/analytics/src/main/resources/db/migration"))
                .failOnMissingLocations(true).load();
        flyway.migrate();
        flyway.validate();
    }

    Process launch(String host, int port, CoreRecoveryBroker broker) {
        return launch(host, port, broker, Map.of());
    }

    Process launch(String host, int port, CoreRecoveryBroker broker, Map<String, String> overrides) {
        var runtime = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx256m", "-jar", ROOT.resolve("services/analytics/target/analytics-service-0.1.0-SNAPSHOT.jar").toString(),
                "--server.port=0").redirectErrorStream(true)
                .redirectOutput(directory.resolve("analytics-inbox-" + UUID.randomUUID() + ".log").toFile());
        runtime.environment().putAll(broker.environment("analytics"));
        runtime.environment().putAll(Map.of("SDU_ANALYTICS_JDBC_URL", jdbc(host, port),
                "SDU_ANALYTICS_DB_PASSWORD_FILE", directory.resolve("analytics_runtime").toString(),
                "SDU_ANALYTICS_INBOX_ENABLED", "true"));
        runtime.environment().putAll(overrides);
        try {
            return runtime.start();
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private static String jdbc(String host, int port) {
        return "jdbc:postgresql://%s:%d/analytics_db?connectTimeout=2".formatted(host, port);
    }

    static void stop(Process process) throws Exception {
        process.destroy();
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
    }
}
