package vn.sdu.infrastructure;

import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.json.JsonMapper;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.utility.ResourceReaper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FoundationCompose implements AutoCloseable {
    static final List<String> S1_SERVICES = List.of("student-service", "catalog-service", "enrollment-service", "billing-service");
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root")).toAbsolutePath().normalize();
    private static final JsonMapper JSON = new JsonMapper();
    private final Path directory;
    private final List<String> compose;
    private final String project;
    private final String origin;
    private final String issuerOrigin;
    private final String webOrigin;
    private final MoodleTestTarget moodle = MoodleTestTarget.configured();
    private final String brokerProbePassword = secret();
    private KeycloakTokens tokens;

    FoundationCompose(Path directory) throws Exception {
        this(directory, null);
    }

    FoundationCompose(Path directory, Path realmFixture) throws Exception {
        this(directory, realmFixture, false);
    }

    FoundationCompose(Path directory, Path realmFixture, boolean s1) throws Exception {
        this(directory, realmFixture, s1, false);
    }

    FoundationCompose(Path directory, Path realmFixture, boolean s1, boolean s3) throws Exception {
        this(directory, realmFixture, s1, s3, null);
    }

    FoundationCompose(Path directory, Path realmFixture, boolean s1, boolean s3, String webOrigin) throws Exception {
        this(directory, realmFixture, s1, s3, webOrigin, false);
    }

    FoundationCompose(Path directory, Path realmFixture, boolean s1, boolean s3, String webOrigin,
                      boolean analyticsGateway) throws Exception {
        this(directory, realmFixture, s1, s3, webOrigin, analyticsGateway, false);
    }

    FoundationCompose(Path directory, Path realmFixture, boolean s1, boolean s3, String webOrigin,
                      boolean analyticsGateway, boolean commitTimestamps) throws Exception {
        this.directory = directory;
        int port = gatewayPort();
        origin = "https://localhost:" + port;
        issuerOrigin = s1 ? "https://sdu-s1.test:" + port : origin;
        this.webOrigin = webOrigin == null ? origin : webOrigin;
        project = "sdu-s0-smoke-" + UUID.randomUUID();
        DockerClientFactory.instance().client();
        ResourceReaper.instance().registerLabelsFilterForCleanup(
                Map.of("com.docker.compose.project", project));
        Path env = prepareEnvironment(port, s1, s3, analyticsGateway);
        var command = new ArrayList<>(List.of("docker", "compose", "--project-name", project,
                "--env-file", "infra/images.lock.env", "--env-file", env.toString(),
                "-f", "infra/compose/compose.yaml", "--profile", s1 ? "s1" : "foundation"));
        if (s3) command.addAll(List.of("--profile", "s3"));
        if (s3 && analyticsGateway) command.addAll(List.of("--profile", "s4"));
        var overrides = new java.util.LinkedHashMap<String, Object>();
        if (realmFixture != null) {
            var mount = Map.of("type", "bind", "source", realmFixture.toString().replace('\\', '/'),
                    "target", "/opt/sdu/keycloak/sdu-realm.json", "read_only", true);
            overrides.put("keycloak-migrate", Map.of("volumes", List.of(mount)));
        }
        if (commitTimestamps) {
            overrides.put("postgres", Map.of("command", List.of("postgres", "-c", "track_commit_timestamp=on")));
        }
        if (!overrides.isEmpty()) {
            Path overlay = directory.resolve("fixture-compose.json");
            JSON.writeValue(overlay.toFile(), Map.of("services", overrides));
            command.addAll(List.of("-f", overlay.toString()));
        }
        compose = List.copyOf(command);
    }

    FoundationCompose(FoundationCompose checkpointSource, Path directory) throws Exception {
        this.directory = Files.createDirectory(directory);
        int port = gatewayPort();
        origin = "https://localhost:" + port;
        issuerOrigin = checkpointSource.issuerOrigin;
        webOrigin = checkpointSource.webOrigin;
        project = "sdu-s5-recovery-" + UUID.randomUUID();
        ResourceReaper.instance().registerLabelsFilterForCleanup(Map.of("com.docker.compose.project", project));
        for (String name : List.of("db", "rabbit", "migration", "runtime", "gateway", "tls")) {
            Path target = Files.createDirectory(directory.resolve(name));
            try (var children = Files.list(checkpointSource.directory.resolve(name))) {
                for (var child : children.toList()) Files.copy(child, target.resolve(child.getFileName()));
            }
        }
        for (String name : List.of("postgres-admin", "soap")) {
            Files.copy(checkpointSource.directory.resolve(name), directory.resolve(name));
        }
        String from = checkpointSource.directory.toString().replace('\\', '/');
        String to = directory.toString().replace('\\', '/');
        var settings = Files.readAllLines(checkpointSource.directory.resolve("compose.env")).stream()
                .map(line -> line.startsWith("SDU_HTTPS_PORT=") ? "SDU_HTTPS_PORT=" + port : line.replace(from, to))
                .toList();
        Path env = Files.write(directory.resolve("compose.env"), settings);
        // Restore into a verified empty volume without copying image files from the mount point.
        Path restoreOverlay = directory.resolve("restore-compose.json");
        var brokerVolume = Map.of("type", "volume", "source", "rabbitmq_data", "target", "/var/lib/rabbitmq",
                "volume", Map.of("nocopy", true));
        JSON.writeValue(restoreOverlay.toFile(), Map.of("services",
                Map.of("rabbitmq", Map.of("volumes", List.of(brokerVolume)))));
        compose = List.of("docker", "compose", "--project-name", project, "--env-file", "infra/images.lock.env",
                "--env-file", env.toString(), "-f", "infra/compose/compose.yaml", "-f", restoreOverlay.toString(),
                "--profile", "s1", "--profile", "s3", "--profile", "s4");
    }

    private static int gatewayPort() throws IOException {
        if (!System.getProperty("os.name").startsWith("Windows")) {
            try (var available = new ServerSocket(0)) {
                return available.getLocalPort();
            }
        }
        // Keycloak needs the final HTTPS issuer well before Compose binds the Gateway.
        // On Windows, avoid the default outbound ephemeral port range during that gap.
        for (int probe = 0; probe < 32; probe++) {
            int port = ThreadLocalRandom.current().nextInt(20_000, 30_000);
            try (var available = new ServerSocket()) {
                available.setReuseAddress(false);
                available.bind(new InetSocketAddress("127.0.0.1", port));
                return port;
            } catch (BindException occupied) {
                // Probe another port before starting any containers.
            }
        }
        throw new BindException("No available loopback Gateway port in Windows fixture range 20000-29999");
    }

    void up() throws Exception {
        command("config", "--quiet");
        var services = command("config", "--services").lines().toList();
        assertTrue(services.containsAll(List.of("postgres", "rabbitmq", "keycloak-migrate",
                "keycloak-grants", "keycloak", "gateway")), () -> "Incomplete foundation: " + services);
        try {
            command("up", "--detach", "--wait", "--wait-timeout", "160");
        } catch (AssertionError | Exception startupFailure) {
            try {
                String postgres = command("ps", "--all", "--quiet", "postgres").strip();
                if (!postgres.isEmpty()) {
                    String state = run(List.of("docker", "inspect", "--format",
                            "status={{.State.Status}} exit={{.State.ExitCode}} oom={{.State.OOMKilled}} "
                                    + "health={{json .State.Health}}", postgres));
                    // Keep startup signals without including SQL statements or fixture secret values.
                    String logs = run(List.of("docker", "logs", "--timestamps", "--tail", "80", postgres))
                            .lines().filter(line -> line.matches(".*(database system is ready to accept connections|"
                                    + "PostgreSQL init process complete|No space left on device|Cannot allocate memory|"
                                    + "Missing or unreadable PostgreSQL password file for [a-z_]+).*"))
                            .collect(java.util.stream.Collectors.joining("\n"));
                    startupFailure.addSuppressed(new IllegalStateException("PostgreSQL fixture " + state + logs));
                }
            } catch (Exception | AssertionError diagnosticFailure) {
                startupFailure.addSuppressed(new IllegalStateException("PostgreSQL fixture diagnostics unavailable",
                        diagnosticFailure));
            }
            throw startupFailure;
        }
    }

    void upS1() throws Exception {
        upCore(false);
    }

    void upS3() throws Exception {
        upCore(true);
    }

    void upSystem() throws Exception {
        upSystem(null);
    }

    void upSystem(String bootstrapAudit) throws Exception {
        Files.writeString(directory.resolve("rabbit/quorum-observer"), secret());
        upS3();
        migrateAnalytics();
        if (bootstrapAudit != null) {
            ownerScript("analytics", ROOT.resolve("docs/runbooks/analytics-bootstrap-authorization.sql"),
                    Map.of("actor", "compose-recovery-operator", "audit_reference", bootstrapAudit));
        }
        startAnalytics();
    }

    void upAnalytics() throws Exception {
        Files.writeString(directory.resolve("rabbit/quorum-observer"), secret());
        command("--profile", "s4", "config", "--quiet");
        command("up", "--detach", "--wait", "--wait-timeout", "160", "postgres", "rabbitmq", "keycloak");
        String runtimeImage = Files.readAllLines(ROOT.resolve("infra/images.lock.env")).stream()
                .filter(line -> line.startsWith("JAVA_RUNTIME_IMAGE="))
                .map(line -> line.substring("JAVA_RUNTIME_IMAGE=".length())).findFirst().orElseThrow();
        migrate(runtimeImage, "student", "services/student");
        migrate(runtimeImage, "enrollment", "services/enrollment");
        migrate(runtimeImage, "analytics", "services/analytics", "services/analytics/target/analytics-service");
        try {
            command("--profile", "s1", "--profile", "s4", "up", "--detach", "--wait", "--wait-timeout", "160",
                    "student-service", "enrollment-service", "analytics-service");
            awaitAnalyticsSample();
        } catch (AssertionError failed) {
            var diagnostics = command("--profile", "s1", "--profile", "s4", "logs", "--no-color", "--tail", "100",
                    "analytics-service");
            diagnostics.lines().filter(line -> line.contains("Caused by:") || line.contains("required property"))
                    .forEach(System.out::println);
            throw failed;
        }
    }

    private void migrateAnalytics() throws Exception {
        String runtimeImage = Files.readAllLines(ROOT.resolve("infra/images.lock.env")).stream()
                .filter(line -> line.startsWith("JAVA_RUNTIME_IMAGE="))
                .map(line -> line.substring("JAVA_RUNTIME_IMAGE=".length())).findFirst().orElseThrow();
        migrate(runtimeImage, "analytics", "services/analytics", "services/analytics/target/analytics-service");
    }

    private void startAnalytics() throws Exception {
        start("analytics-service");
        awaitAnalyticsSample();
    }

    private void awaitAnalyticsSample() throws Exception {
        BillingInboxFixture.await("valid Compose Analytics sample", () -> "t".equals(ownerSql("analytics", """
                SELECT EXISTS (SELECT FROM analytics_operational_sample WHERE valid)
                """)));
    }

    private void upCore(boolean s3) throws Exception {
        command("config", "--quiet");
        var services = command("config", "--services").lines().toList();
        assertTrue(services.containsAll(S1_SERVICES), () -> "Incomplete S1 profile: " + services);
        if (s3) {
            assertTrue(services.containsAll(List.of("camel-esb", "legacy-accounting-soap")),
                    () -> "Incomplete S3 profile: " + services);
        }
        command("up", "--detach", "--wait", "--wait-timeout", "160", "postgres", "rabbitmq", "keycloak");
        String runtimeImage = Files.readAllLines(ROOT.resolve("infra/images.lock.env")).stream()
                .filter(line -> line.startsWith("JAVA_RUNTIME_IMAGE="))
                .map(line -> line.substring("JAVA_RUNTIME_IMAGE=".length())).findFirst().orElseThrow();
        for (String owner : List.of("student", "catalog", "enrollment", "billing")) {
            migrate(runtimeImage, owner, "services/" + owner);
        }
        if (s3) {
            migrate(runtimeImage, "integration", "integrations/camel-esb");
            migrate(runtimeImage, "legacy_accounting", "external/legacy-accounting-soap");
        }
        command("run", "--rm", "--no-deps", "-T",
                "-v", mount(ROOT.resolve("infra/keycloak/sdu-realm.json"), "/s1-realm.json"),
                "-e", "SDU_STUDENT_SEED_ACTOR_ISSUER=" + issuerOrigin + "/realms/sdu",
                "-e", "SDU_STUDENT_SEED_ACTOR_SUBJECT=compose-s1-fixture", "student-service",
                "java", "-jar", "/opt/sdu/service.jar", "seed", "/s1-realm.json");
        try {
            if (s3) {
                var core = new ArrayList<>(List.of("up", "--detach", "--wait", "--wait-timeout", "160"));
                core.addAll(S1_SERVICES);
                command(core.toArray(String[]::new));
                start("legacy-accounting-soap");
                start("camel-esb");
                start("gateway");
            } else {
                command("up", "--detach", "--wait", "--wait-timeout", "160");
            }
        } catch (AssertionError failed) {
            if (s3) {
                var diagnostics = command("logs", "--no-color", "--tail", "100", "camel-esb", "legacy-accounting-soap");
                diagnostics.lines().filter(line -> line.contains("Caused by:") || line.contains("APPLICATION FAILED")
                                || line.contains("failed to start") || line.contains("Error:")
                                || line.contains("Health contributor")
                                || line.contains("required a bean") || line.contains("Cannot find")
                                || line.contains("required property") || line.contains("No such file"))
                        .forEach(System.out::println);
            }
            throw failed;
        }
        assertEquals(issuerOrigin + "/realms/sdu", issuer());
    }

    private void migrate(String runtimeImage, String owner, String module) throws Exception {
        migrate(runtimeImage, owner, module, "services/student/target/student-service");
    }

    private void migrate(String runtimeImage, String owner, String module, String flywayArtifact) throws Exception {
        flyway(runtimeImage, owner, module, flywayArtifact, false);
    }

    void validateRecoveredSchemas(String runtimeImage) throws Exception {
        for (String owner : List.of("student", "catalog", "enrollment", "billing", "analytics")) {
            flyway(runtimeImage, owner, "services/" + owner, "services/analytics/target/analytics-service", true);
        }
        flyway(runtimeImage, "integration", "integrations/camel-esb", "services/analytics/target/analytics-service", true);
        flyway(runtimeImage, "legacy_accounting", "external/legacy-accounting-soap",
                "services/analytics/target/analytics-service", true);
    }

    private void flyway(String runtimeImage, String owner, String module, String flywayArtifact, boolean validateOnly)
            throws Exception {
        var command = new ArrayList<>(List.of("docker", "run", "--rm", "--network", project + "_internal",
                    "-v", mount(ROOT.resolve(flywayArtifact + "-0.1.0-SNAPSHOT.jar"), "/flyway-dependencies.jar"),
                    "-v", mount(ROOT.resolve("tests/infrastructure/target/test-classes"), "/s1-classes"),
                    "-v", mount(ROOT.resolve(module + "/src/main/resources/db/migration"), "/s1-migrations"),
                    "-v", mount(directory.resolve("db/" + owner + "_migration"), "/s1-migration-password"),
                    runtimeImage, "java", "-Dloader.path=/s1-classes", "-Dloader.main=vn.sdu.infrastructure.S1Flyway",
                    "-cp", "/flyway-dependencies.jar", "org.springframework.boot.loader.launch.PropertiesLauncher", owner));
        if (validateOnly) command.add("validate");
        run(command);
    }

    private static String mount(Path source, String target) {
        return source.toAbsolutePath().normalize().toString().replace('\\', '/') + ":" + target + ":ro";
    }

    String origin() {
        return origin;
    }

    String issuer() throws Exception {
        return JSON.readTree(https("/realms/sdu/.well-known/openid-configuration"))
                .required("issuer").asString();
    }

    private KeycloakTokens tokens() throws Exception {
        if (tokens == null) {
            tokens = newTokens();
        }
        return tokens;
    }

    private KeycloakTokens newTokens() throws Exception {
        return new KeycloakTokens(origin, directory.resolve("tls/https.p12"),
                Files.readString(directory.resolve("runtime/KC_HTTPS_KEY_STORE_PASSWORD")),
                issuerOrigin + "/realms/sdu", webOrigin.equals(origin) ? origin + "/callback" : webOrigin + "/auth/callback");
    }

    String studentToken() throws Exception {
        return studentToken("sdu-test-student");
    }

    String studentToken(String username) throws Exception {
        return userToken(username, "STUDENT");
    }

    String userToken(String username, String role) throws Exception {
        return newTokens().userAccessToken(username,
                Files.readString(directory.resolve("migration/SDU_" + role + "_SEED_PASSWORD")));
    }

    String serviceToken() throws Exception {
        return serviceToken("enrollment", "student.eligibility.read");
    }

    String serviceToken(String client, String scope) throws Exception {
        var name = "SDU_" + client.toUpperCase(java.util.Locale.ROOT) + "_CLIENT_SECRET";
        return tokens().serviceAccessToken(client, Files.readString(directory.resolve("migration").resolve(name)), scope);
    }

    String academicAdminToken() throws Exception {
        return newTokens().userAccessToken("sdu-test-academic-admin",
                Files.readString(directory.resolve("migration/SDU_ACADEMIC_ADMIN_SEED_PASSWORD")));
    }

    String financeAdminToken() throws Exception {
        return newTokens().userAccessToken("sdu-test-finance-admin",
                Files.readString(directory.resolve("migration/SDU_FINANCE_ADMIN_SEED_PASSWORD")));
    }

    String systemAdminToken() throws Exception {
        return newTokens().userAccessToken("sdu-test-system-admin",
                Files.readString(directory.resolve("migration/SDU_SYSTEM_ADMIN_SEED_PASSWORD")));
    }

    int status(String method, String path, String token, String body, String origin) throws Exception {
        return tokens().status(method, path, token, body, origin);
    }

    HttpResponse<String> request(String method, String path, String token, String body,
                                 Map<String, String> headers) throws Exception {
        return tokens().request(method, path, token, body, headers, false);
    }

    int chunkedPostStatus(String path, String token, String body) throws Exception {
        return tokens().status("POST", path, token, body, null, true);
    }

    String https(String path) throws Exception {
        return run(List.of("curl", "--silent", "--show-error", "--fail", "--max-time", "15",
                "--cacert", directory.resolve("tls/issuer-ca.pem").toString(), origin + path));
    }

    void restart() throws Exception {
        command("stop");
        command("up", "--detach", "--wait", "--wait-timeout", "160");
    }

    void stop(String service) throws Exception {
        command("stop", service);
    }

    void start(String service) throws Exception {
        command("up", "--no-deps", "--detach", "--wait", "--wait-timeout", "120", service);
    }

    String instance(String service) throws Exception {
        var id = command("ps", "-q", service).strip();
        assertTrue(!id.isEmpty(), service + " is missing");
        return run(List.of("docker", "inspect", "--format", "{{.Id}} {{.State.StartedAt}}", id)).strip();
    }

    tools.jackson.databind.JsonNode moodleFixture() throws Exception {
        return JSON.readTree(moodle.runtimeDirectory(ROOT).resolve("fixture.json").toFile());
    }

    void verifyMapping(String type, UUID internal, long external, String admin) throws Exception {
        var body = JSON.createObjectNode().put("externalId", external).put("reason", "S3 private Moodle Compose smoke");
        var response = request("PUT", "/api/v1/integrations/mappings/" + type + "/" + internal,
                admin, body.toString(), Map.of());
        assertEquals(201, response.statusCode(), response::body);
        assertEquals("VERIFIED", JSON.readTree(response.body()).required("status").asString());
    }

    void moodleNetwork(boolean connected) throws Exception {
        var esb = command("ps", "-q", "camel-esb").strip();
        run(List.of("docker", "network", connected ? "connect" : "disconnect", moodle.network(), esb));
    }

    String privateGet(String service, String path) throws Exception {
        return commandWithInput("""
                exec 3<>/dev/tcp/127.0.0.1/8080
                printf 'GET %s HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' "$1" >&3
                cat <&3
                """, "exec", "-T", service, "/bin/bash", "-es", "--", path);
    }

    String privateGet(String service, String path, String token) throws Exception {
        return commandWithInput("""
                exec 3<>/dev/tcp/127.0.0.1/8080
                printf 'GET %s HTTP/1.0\r\nHost: localhost\r\nAuthorization: Bearer %s\r\n\r\n' "$1" "$2" >&3
                cat <&3
                """, "exec", "-T", service, "/bin/bash", "-es", "--", path, token);
    }

    String runtimeResources() throws Exception {
        var containers = command("ps", "-q", "camel-esb", "legacy-accounting-soap").lines().toList();
        var args = new ArrayList<>(List.of("docker", "stats", "--no-stream", "--format",
                "{{.Name}} CPU={{.CPUPerc}} Memory={{.MemUsage}} PIDs={{.PIDs}}"));
        args.addAll(containers);
        return run(args) + ownerSql("legacy_accounting", """
                SELECT usename || ' database=' || datname || ' live_connections=' || count(*)
                FROM pg_stat_activity WHERE usename IN ('legacy_accounting_runtime','integration_runtime')
                GROUP BY usename,datname ORDER BY usename
                """);
    }

    void assertNoSecretsInRuntimeLogs(String... accessTokens) throws Exception {
        String logs = command("logs", "--no-color", "camel-esb", "legacy-accounting-soap", "billing-service", "gateway");
        for (String token : accessTokens) assertFalse(logs.contains(token), "JWT appeared in application logs");
        for (Path file : List.of(directory.resolve("soap"), directory.resolve("db/integration_runtime"),
                directory.resolve("db/legacy_accounting_runtime"), directory.resolve("rabbit/integration"),
                directory.resolve("migration/SDU_INTEGRATION_CLIENT_SECRET"),
                moodle.runtimeDirectory(ROOT).resolve("token"))) {
            assertFalse(logs.contains(Files.readString(file).strip()), "A mounted secret appeared in application logs");
        }
        String basic = encode("integration:" + Files.readString(directory.resolve("soap")).strip());
        assertFalse(logs.contains(basic), "SOAP Basic credential appeared in application logs");
    }

    void assertPrivate(String service, int port) throws Exception {
        String id = command("ps", "-q", service).strip();
        assertTrue(!id.isEmpty(), service + " is missing");
        String published = run(List.of("docker", "inspect", "--format",
                "{{json .NetworkSettings.Ports}}", id));
        assertTrue(JSON.readTree(published).path(port + "/tcp").isMissingNode()
                || JSON.readTree(published).path(port + "/tcp").isNull());
    }

    String sql(String sql) throws Exception {
        return ownerSql("student", sql);
    }

    String billingSql(String sql) throws Exception {
        return ownerSql("billing", sql);
    }

    String enrollmentSql(String sql) throws Exception {
        return ownerSql("enrollment", sql);
    }

    String ownerSql(String owner, String sql) throws Exception {
        return commandWithInput("""
                export PGPASSWORD="$(cat "/run/secrets/sdu-db/${1}_migration")"
                sql="$(printf '%s' "$2" | base64 -d)"
                exec psql -X -At -v ON_ERROR_STOP=1 -h localhost -U "${1}_migration" -d "${1}_db" -c "$sql"
                """, "exec", "-T", "postgres", "/bin/bash", "-es", "--", owner, encode(sql)).strip();
    }

    String ownerScript(String owner, Path script, Map<String, String> variables) throws Exception {
        return ownerScript(owner, script, variables, "/");
    }

    String ownerScript(String owner, Path script, Map<String, String> variables, String workDirectory) throws Exception {
        var args = new ArrayList<>(List.of("exec", "-T", "--workdir", workDirectory, "postgres", "/bin/bash", "-es", "--", owner,
                encode(Files.readString(script))));
        variables.forEach((key, value) -> args.addAll(List.of("-v", key + "=" + value)));
        return commandWithInput("""
                set -o pipefail
                role="${1}_migration"
                db="${1}_db"
                sql="$2"
                shift 2
                export PGPASSWORD="$(cat "/run/secrets/sdu-db/$role")"
                printf '%s' "$sql" | base64 -d | psql -X -qAt -v ON_ERROR_STOP=1 -h localhost -U "$role" -d "$db" "$@"
                """, args.toArray(String[]::new));
    }

    String project() {
        return project;
    }

    void prepareBrokerProbe() throws Exception {
        command("exec", "-T", "rabbitmq", "rabbitmqctl", "-q", "add_user",
                "s0_smoke", brokerProbePassword);
        command("exec", "-T", "rabbitmq", "rabbitmqctl", "-q", "set_user_tags",
                "s0_smoke", "management");
        command("exec", "-T", "rabbitmq", "rabbitmqctl", "-q", "set_permissions",
                "-p", "sdu", "s0_smoke", "^$", "^sdu\\.domain\\.events\\.v1$", "^sdu\\.enrollment\\.events\\.v1$");
    }

    String brokerPost(String endpoint, String body) throws Exception {
        String authorization = Base64.getEncoder().encodeToString(
                ("s0_smoke:" + brokerProbePassword).getBytes(StandardCharsets.US_ASCII));
        String response = commandWithInput("""
                body="$(printf '%s' "$2" | base64 -d)"
                exec 3<>/dev/tcp/127.0.0.1/15672
                printf 'POST %s HTTP/1.0\\r\\nHost: localhost\\r\\nAuthorization: Basic %s\\r\\nContent-Type: application/json\\r\\nContent-Length: %s\\r\\n\\r\\n%s' "$1" "$3" "${#body}" "$body" >&3
                cat <&3
                """, "exec", "-T", "rabbitmq", "/bin/bash", "-es", "--", endpoint, encode(body), authorization);
        String[] parts = response.split("\\r?\\n\\r?\\n", 2);
        assertTrue(parts[0].startsWith("HTTP/1.0 200 ") || parts[0].startsWith("HTTP/1.1 200 "),
                () -> "Broker management response: " + parts[0].lines().findFirst().orElse(""));
        return parts[1];
    }

    private Path prepareEnvironment(int port, boolean s1, boolean s3, boolean analyticsGateway) throws Exception {
        Path db = Files.createDirectory(directory.resolve("db"));
        Path rabbit = Files.createDirectory(directory.resolve("rabbit"));
        Path migration = Files.createDirectory(directory.resolve("migration"));
        Path runtime = Files.createDirectory(directory.resolve("runtime"));
        Path gateway = Files.createDirectory(directory.resolve("gateway"));
        Path tls = Files.createDirectory(directory.resolve("tls"));

        for (String owner : List.of("student", "catalog", "enrollment", "billing", "analytics",
                "integration", "legacy_accounting", "keycloak")) {
            Files.writeString(db.resolve(owner + "_migration"), secret());
            Files.writeString(db.resolve(owner + "_runtime"), secret());
        }
        for (String service : List.of("student", "catalog", "enrollment", "billing",
                "analytics", "integration", "observer")) {
            Files.writeString(rabbit.resolve(service), secret());
        }
        Files.copy(db.resolve("keycloak_migration"), migration.resolve("KC_DB_PASSWORD"));
        Files.copy(db.resolve("keycloak_runtime"), runtime.resolve("KC_DB_PASSWORD"));
        for (String service : List.of("STUDENT", "CATALOG", "ENROLLMENT", "BILLING", "ANALYTICS", "INTEGRATION")) {
            Files.writeString(migration.resolve("SDU_" + service + "_CLIENT_SECRET"), secret());
        }
        for (String role : List.of("STUDENT", "ACADEMIC_ADMIN", "FINANCE_ADMIN", "SYSTEM_ADMIN")) {
            Files.writeString(migration.resolve("SDU_" + role + "_SEED_PASSWORD"), secret());
        }
        String tlsPassword = secret();
        Files.writeString(runtime.resolve("KC_HTTPS_KEY_STORE_PASSWORD"), tlsPassword);
        Files.writeString(gateway.resolve("server.ssl.key-store-password"), tlsPassword);
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        run(List.of(keytool, "-genkeypair", "-alias", "sdu", "-keyalg", "RSA", "-dname", "CN=localhost",
                "-ext", "SAN=dns:localhost,dns:keycloak,dns:sdu-s1.test", "-keystore", tls.resolve("https.p12").toString(),
                "-storepass", tlsPassword, "-validity", "1"));
        run(List.of(keytool, "-exportcert", "-rfc", "-alias", "sdu", "-keystore", tls.resolve("https.p12").toString(),
                "-storepass", tlsPassword, "-file", tls.resolve("issuer-ca.pem").toString()));
        Path admin = Files.writeString(directory.resolve("postgres-admin"), secret());

        var settings = new ArrayList<>(List.of(
                setting("SDU_DB_PASSWORD_DIR", db),
                setting("SDU_RABBIT_PASSWORD_DIR", rabbit),
                setting("SDU_KEYCLOAK_MIGRATION_SECRETS", migration),
                setting("SDU_KEYCLOAK_RUNTIME_SECRETS", runtime),
                setting("SDU_GATEWAY_SECRETS", gateway),
                setting("SDU_TLS_DIR", tls),
                setting("SDU_POSTGRES_ADMIN_PASSWORD_FILE", admin),
                "SDU_HTTPS_PORT=" + port,
                "SDU_IAM_HOST=keycloak",
                "SDU_IAM_BASE_URL=" + issuerOrigin,
                "SDU_IAM_PUBLIC_HOST=" + (s1 ? "sdu-s1.test" : "gateway"),
                "SDU_GATEWAY_TLS_PORT=" + (s1 ? port : 8443),
                "SDU_GATEWAY_PROFILES=" + (s1 ? "foundation,s1" : "foundation"),
                "SDU_WEB_ORIGIN=" + webOrigin));
        if (s3) {
            Path moodleRuntime = moodle.runtimeDirectory(ROOT);
            var fixture = moodleFixture();
            settings.add(setting("SDU_MOODLE_TOKEN_FILE", moodleRuntime.resolve("token")));
            settings.add("SDU_MOODLE_NETWORK=" + moodle.network());
            settings.add("SDU_MOODLE_HTTP_AUTHORITY=" + moodle.origin().getAuthority());
            settings.add("MOODLE_STUDENT_ROLE_ID=" + fixture.required("studentRole").asLong());
            settings.add("MOODLE_COURSE_READBACK_WITNESS_ID=" + fixture.required("enrolled").asLong());
            settings.add("SDU_GATEWAY_INTEGRATION_BASE_URL=http://camel-esb:8080");
            settings.add(setting("SDU_ACCOUNTING_PASSWORD_FILE", Files.writeString(directory.resolve("soap"), secret())));
        }
        if (analyticsGateway) settings.add("SDU_GATEWAY_ANALYTICS_BASE_URL=http://analytics-service:8080");
        return Files.write(directory.resolve("compose.env"), settings);
    }

    private static String setting(String name, Path path) {
        return name + "='" + path.toString().replace('\\', '/') + "'";
    }

    private static String secret() {
        return UUID.randomUUID().toString();
    }

    private static String encode(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    String command(String... arguments) throws Exception {
        return commandWithInput("", arguments);
    }

    String commandWithInput(String input, String... arguments) throws Exception {
        var complete = new ArrayList<>(compose);
        complete.addAll(List.of(arguments));
        return run(complete, input);
    }

    String run(List<String> arguments) throws Exception {
        return run(arguments, "");
    }

    String run(List<String> arguments, String input) throws Exception {
        var output = Files.createTempFile(directory, "command-output-", ".log");
        var process = new ProcessBuilder(arguments).directory(ROOT.toFile())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try (var stdin = process.getOutputStream()) {
            stdin.write(input.getBytes(StandardCharsets.UTF_8));
        }
        if (!process.waitFor(185, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException(arguments.getFirst() + " timed out");
        }
        String result = Files.readString(output);
        assertEquals(0, process.exitValue(), () -> arguments.getFirst() + " failed:\n" + result);
        return result;
    }

    @Override
    public void close() throws Exception {
        // Some fixtures activate additional profiles for individual commands.
        command("--profile", "*", "down");
    }
}
