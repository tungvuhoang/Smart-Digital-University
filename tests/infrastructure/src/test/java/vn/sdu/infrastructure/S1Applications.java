package vn.sdu.infrastructure;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.flywaydb.core.Flyway;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

import static org.junit.jupiter.api.Assertions.*;

final class S1Applications implements AutoCloseable {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final Pattern NETTY_PORT = Pattern.compile("Netty started on port (\\d+)");
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    private final Path directory;
    private final Path identity;
    private final Path passwords;
    private final List<Application> applications = new ArrayList<>();
    private FoundationCompose foundation;
    private PostgreSQLContainer<?> postgres;
    private String issuer;

    S1Applications(Path directory) {
        this.directory = directory;
        identity = directory.resolve("foundation");
        passwords = directory.resolve("databases");
    }

    void start() throws Exception {
        start(null);
    }

    void start(Path realmFixture) throws Exception {
        start(realmFixture, null);
    }

    void start(Path realmFixture, Integer maxConnections) throws Exception {
        start(realmFixture, maxConnections, false);
    }

    void start(Path realmFixture, Integer maxConnections, boolean trackCommitTimestamps) throws Exception {
        foundation = new FoundationCompose(Files.createDirectory(identity), realmFixture);
        Files.createDirectory(passwords);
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
        if (maxConnections != null) {
            postgres.withCommand("postgres", "-c", "max_connections=" + maxConnections,
                    "-c", "fsync=on", "-c", "synchronous_commit=on");
        }
        if (trackCommitTimestamps) {
            postgres.withCommand("postgres", "-c", "track_commit_timestamp=on",
                    "-c", "fsync=on", "-c", "synchronous_commit=on");
        }
        postgres.start();
        for (String service : List.of("student", "catalog", "enrollment", "billing")) {
            Flyway.configure().dataSource(jdbc(service), service + "_migration", password(service, "migration"))
                    .locations("filesystem:" + ROOT.resolve("services/" + service + "/src/main/resources/db/migration"))
                    .load().migrate();
        }
        foundation.up();
        issuer = foundation.issuer();

        seedStudents(ROOT.resolve("infra/keycloak/sdu-realm.json"));
    }

    void seedStudents(Path manifest) throws Exception {
        Path log = Files.createTempFile(directory, "seed-", ".log");
        var seed = command(serviceJar("student"), log, "seed", manifest.toString());
        seed.environment().putAll(serviceEnvironment("student"));
        seed.environment().put("SDU_STUDENT_SEED_ACTOR_ISSUER", issuer);
        seed.environment().put("SDU_STUDENT_SEED_ACTOR_SUBJECT", "integration-fixture");
        var process = seed.start();
        try {
            assertTrue(process.waitFor(25, TimeUnit.SECONDS), "Student seed did not finish");
            assertEquals(0, process.exitValue(), () -> "Student seed failed. See " + log);
        } finally {
            stop(process);
        }
    }

    FoundationCompose foundation() {
        return foundation;
    }

    void migrateAnalytics() throws Exception {
        var migration = Flyway.configure().dataSource(jdbc("analytics"), "analytics_migration", password("analytics", "migration"))
                .locations("filesystem:" + ROOT.resolve("services/analytics/src/main/resources/db/migration")).load();
        migration.migrate();
        migration.validate();
    }

    void authorizeFirstAnalyticsBoot() throws Exception {
        try (var db = connection("analytics"); var sql = db.createStatement()) {
            sql.executeUpdate("""
                    INSERT INTO analytics_capture_authorization(mode, boundary, actor, audit_reference)
                    VALUES ('FRESH_BOOTSTRAP', clock_timestamp(), 'fixture', 'isolated-first-deployment')
                    """);
        }
    }

    Connection restoreAnalyticsCheckpoint() throws Exception {
        var backup = postgres.execInContainer("pg_dump", "-U", "sdu_admin", "--format=custom",
                "--file=/tmp/analytics-checkpoint.dump", "analytics_db");
        assertEquals(0, backup.getExitCode(), backup.getStderr());
        var inventory = postgres.execInContainer("pg_restore", "--list", "/tmp/analytics-checkpoint.dump");
        assertEquals(0, inventory.getExitCode(), inventory.getStderr());
        assertTrue(inventory.getStdout().contains("TABLE DATA public term_cohorts analytics_migration"));
        var checksum = postgres.execInContainer("sha256sum", "/tmp/analytics-checkpoint.dump");
        assertEquals(0, checksum.getExitCode(), checksum.getStderr());
        var created = postgres.execInContainer("createdb", "-U", "sdu_admin", "-O", "analytics_migration",
                "analytics_restore_witness");
        assertEquals(0, created.getExitCode(), created.getStderr());
        var restored = postgres.execInContainer("pg_restore", "-U", "sdu_admin", "--exit-on-error",
                "--dbname=analytics_restore_witness", "/tmp/analytics-checkpoint.dump");
        assertEquals(0, restored.getExitCode(), restored.getStderr());
        var checked = postgres.execInContainer("sha256sum", "/tmp/analytics-checkpoint.dump");
        assertEquals(0, checked.getExitCode(), checked.getStderr());
        assertEquals(checksum.getStdout(), checked.getStdout());
        return DriverManager.getConnection(jdbc("analytics").replace("/analytics_db", "/analytics_restore_witness"),
                "analytics_migration", password("analytics", "migration"));
    }

    void fenceRestoredAnalytics() throws Exception {
        postgres.copyFileToContainer(MountableFile.forHostPath(ROOT.resolve("docs/runbooks/analytics-restore-fence.sql")),
                "/tmp/analytics-restore-fence.sql");
        var fenced = postgres.execInContainer("psql", "-Xq", "-U", "analytics_migration", "-d",
                "analytics_restore_witness", "-v", "actor=restore-test", "-v", "audit_reference=restore-test-checkpoint",
                "-f", "/tmp/analytics-restore-fence.sql");
        assertEquals(0, fenced.getExitCode(), fenced.getStderr());
    }

    Path serviceSecret(String service) {
        return identity.resolve("migration/SDU_" + service.toUpperCase(Locale.ROOT) + "_CLIENT_SECRET");
    }

    Application launch(String service, Map<String, String> extra) throws Exception {
        Path log = Files.createTempFile(directory, service + "-", ".log");
        var command = command(serviceJar(service), log, "--server.port=0");
        command.environment().putAll(serviceEnvironment(service));
        command.environment().putAll(extra);
        return launch(command, log);
    }

    Application launchGateway(Map<String, String> upstreams) throws Exception {
        Path log = Files.createTempFile(directory, "gateway-", ".log");
        var command = command(ROOT.resolve("apps/gateway/target/gateway-0.1.0-SNAPSHOT.jar"), log,
                "--spring.profiles.active=foundation,s1", "--server.port=0", "--server.ssl.enabled=false",
                "--management.server.port=0", "--sdu.gateway.issuer-ca=" + ca(),
                "--spring.cloud.gateway.server.webflux.httpclient.ssl.trusted-x509-certificates[0]=" + ca());
        var env = command.environment();
        env.put("SDU_IAM_BASE_URL", foundation.origin());
        env.put("SDU_ISSUER_UPSTREAM", foundation.origin());
        env.put("SDU_WEB_ORIGIN", foundation.origin());
        env.putAll(upstreams);
        return launch(command, log);
    }

    Map<String, String> integrationIdentity() {
        return Map.of("SDU_INTEGRATION_ISSUER", issuer, "SDU_INTEGRATION_ISSUER_CA", ca().toString(),
                "SDU_INTEGRATION_JWKS_URI", issuer + "/protocol/openid-connect/certs",
                "SDU_INTEGRATION_TOKEN_URI", foundation.origin() + "/realms/sdu/protocol/openid-connect/token",
                "SDU_INTEGRATION_CLIENT_SECRET_FILE", serviceSecret("integration").toString());
    }

    List<Path> logs() {
        return applications.stream().map(Application::log).toList();
    }

    long postgresConnectionRejections() {
        return postgres.getLogs().lines().filter(line -> line.contains("too many clients already")
                || line.contains("connection slots are reserved") || line.contains("remaining connection slots")).count();
    }

    Connection connection(String service) throws Exception {
        return DriverManager.getConnection(jdbc(service), service + "_migration", password(service, "migration"));
    }

    Object scalar(String service, String sql, String id) throws Exception {
        try (var db = connection(service); var query = db.prepareStatement(sql)) {
            query.setObject(1, UUID.fromString(id));
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getObject(1);
            }
        }
    }

    private URI ca() {
        return identity.resolve("tls/issuer-ca.pem").toUri();
    }

    private Path serviceJar(String service) {
        return ROOT.resolve("services/" + service + "/target/" + service + "-service-0.1.0-SNAPSHOT.jar");
    }

    private Map<String, String> serviceEnvironment(String service) {
        String prefix = "SDU_" + service.toUpperCase(Locale.ROOT) + "_";
        return Map.of(prefix + "JDBC_URL", jdbc(service), prefix + "DB_PASSWORD_FILE",
                passwords.resolve(service + "_runtime").toString(), prefix + "ISSUER", issuer,
                prefix + "JWKS_URI", issuer + "/protocol/openid-connect/certs", prefix + "ISSUER_CA", ca().toString());
    }

    private String jdbc(String service) {
        return "jdbc:postgresql://%s:%d/%s_db".formatted(postgres.getHost(), postgres.getMappedPort(5432), service);
    }

    private String password(String service, String access) throws Exception {
        return Files.readString(passwords.resolve(service + "_" + access));
    }

    private static ProcessBuilder command(Path jar, Path log, String... arguments) {
        assertTrue(Files.isRegularFile(jar), () -> "Build the executable artifact first: " + jar);
        var values = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx256m", "-jar", jar.toString()));
        values.addAll(List.of(arguments));
        return new ProcessBuilder(values).redirectErrorStream(true).redirectOutput(log.toFile());
    }

    private Application launch(ProcessBuilder command, Path log) throws Exception {
        var process = command.start();
        try {
            var deadline = Instant.now().plusSeconds(30);
            while (process.isAlive() && Instant.now().isBefore(deadline)) {
                var port = NETTY_PORT.matcher(Files.readString(log));
                if (port.find()) {
                    var app = new Application(URI.create("http://localhost:" + port.group(1)), process, log);
                    var probe = HttpRequest.newBuilder(app.origin().resolve("/actuator/health/liveness"))
                            .timeout(Duration.ofSeconds(2)).build();
                    try {
                        if (HTTP.send(probe, HttpResponse.BodyHandlers.discarding()).statusCode() < 500) {
                            applications.add(app);
                            return app;
                        }
                    } catch (java.io.IOException notListening) {
                        // The process may still be opening the socket.
                    }
                }
                Thread.sleep(100);
            }
            throw new AssertionError("Application did not start. See " + log);
        } catch (Exception | Error failure) {
            try {
                stop(process);
            } catch (Exception | Error cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static void stop(Process process) throws InterruptedException {
        if (process.isAlive()) process.destroy();
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
        }
    }

    @Override
    public void close() throws Exception {
        try {
            for (Application app : applications.reversed()) stop(app.process());
        } finally {
            try {
                if (postgres != null) postgres.stop();
            } finally {
                if (foundation != null) foundation.close();
            }
        }
    }

    record Application(URI origin, Process process, Path log) implements AutoCloseable {
        @Override
        public void close() throws Exception {
            stop(process);
        }
    }
}
