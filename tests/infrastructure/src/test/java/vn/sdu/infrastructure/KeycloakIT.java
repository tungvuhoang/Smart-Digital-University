package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KeycloakIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final String MIGRATION_PASSWORD = UUID.randomUUID().toString();
    private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();
    private static final String CONFIG = "/opt/sdu/keycloak";
    private static final DockerImageName KEYCLOAK = DockerImageName.parse(System.getProperty("sdu.keycloak.image"));
    private static final String ENROLLMENT_CLIENT_SECRET = UUID.randomUUID().toString();
    private static final String STUDENT_PASSWORD = UUID.randomUUID().toString();

    @TempDir
    Path fixture;

    @Test
    void migrationAndRuntimePermissions() throws Exception {
        try (Network network = Network.newNetwork();
             PostgreSQLContainer<?> postgres = postgres(network)) {
            postgres.start();
            migrate(network, STUDENT_PASSWORD);
            var manifest = SeedManifestTest.students();
            Map<String, String> seedSubjects = manifest.stream().collect(Collectors.toMap(
                    SeedManifestTest.StudentFixture::username, item -> item.subject().toString()));
            assertEquals(seedSubjects, seedUsersInRealm(postgres));
            try (var migration = DriverManager.getConnection(
                    jdbc(postgres, "keycloak_db"), "keycloak_migration", MIGRATION_PASSWORD);
                 var statement = migration.createStatement()) {
                statement.execute(Files.readString(ROOT.resolve("infra/keycloak/runtime-grants.sql")));
            }
            try (var runtime = DriverManager.getConnection(
                    jdbc(postgres, "keycloak_db"), "keycloak_runtime", RUNTIME_PASSWORD);
                 var statement = runtime.createStatement();
                 var results = statement.executeQuery("SELECT count(*) FROM databasechangelog")) {
                assertTrue(results.next());
                assertTrue(results.getInt(1) > 0);
                for (String ddl : List.of("CREATE TABLE forbidden(id int)",
                        "CREATE SCHEMA forbidden", "ALTER SCHEMA public RENAME TO forbidden",
                        "ALTER TABLE realm ADD COLUMN forbidden int", "DELETE FROM databasechangelog",
                        "SET ROLE keycloak_migration")) {
                    assertEquals("42501", assertThrows(SQLException.class,
                            () -> statement.execute(ddl)).getSQLState());
                }
                assertEquals("42501", assertThrows(SQLException.class, () -> DriverManager.getConnection(
                        jdbc(postgres, "student_db"), "keycloak_runtime", RUNTIME_PASSWORD)).getSQLState());
            }
            Path tls = tlsFixture();
            String subject;
            try (var keycloak = runtime(network, tls)) {
                keycloak.start();
                var tokens = readyTokens(keycloak, tls);
                tokens.rejectsPlainPkce();
                subject = validUserToken(tokens);
                assertEquals("11000000-0000-4000-8000-000000000001", subject);
                serviceScopesRestricted(tokens);
            }
            repeatDoesNotReset(network, postgres, tls, subject, seedSubjects);
        }
    }

    private void repeatDoesNotReset(Network network, PostgreSQLContainer<?> postgres, Path tls,
                                    String subject, Map<String, String> seedSubjects) throws Exception {
        migrate(network, UUID.randomUUID().toString());
        assertEquals(seedSubjects, seedUsersInRealm(postgres));
        try (var keycloak = runtime(network, tls)) {
            keycloak.start();
            var tokens = readyTokens(keycloak, tls);
            assertEquals(subject, validUserToken(tokens));
            for (String username : List.of("sdu-test-student-100", "sdu-test-student-inactive")) {
                var claims = readyTokens(keycloak, tls).user(username, STUDENT_PASSWORD);
                assertEquals(seedSubjects.get(username), claims.required("sub").asString());
                assertFalse(claims.has("sdu.fixture.status"));
            }
        }
    }

    private static Map<String, String> seedUsersInRealm(PostgreSQLContainer<?> postgres) throws SQLException {
        Map<String, String> subjects = new HashMap<>();
        try (var conn = DriverManager.getConnection(jdbc(postgres, "keycloak_db"),
                     "keycloak_migration", MIGRATION_PASSWORD);
             var query = conn.prepareStatement("""
                     SELECT u.username, u.id FROM user_entity u
                     JOIN realm r ON r.id = u.realm_id
                     WHERE r.name = ? AND u.username LIKE ?
                     """)) {
            query.setString(1, "sdu");
            query.setString(2, "sdu-test-student%");
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    subjects.put(rows.getString("username"), rows.getString("id"));
                }
            }
        }
        return subjects;
    }

    private static KeycloakTokens readyTokens(GenericContainer<?> container, Path tls) throws Exception {
        var tokens = new KeycloakTokens(container.getMappedPort(8443), tls);
        try {
            tokens.awaitIssuer();
        } catch (Exception | AssertionError failure) {
            String log = container.getLogs();
            failure.addSuppressed(new IllegalStateException(log.substring(Math.max(0, log.length() - 4500))));
            throw failure;
        }
        return tokens;
    }

    private static String validUserToken(KeycloakTokens tokens) throws Exception {
        var claims = tokens.user("sdu-test-student", STUDENT_PASSWORD);
        assertEquals("sdu-web", claims.required("azp").asString());
        assertEquals(Set.of("gateway", "student", "catalog", "enrollment", "billing", "analytics", "integration"),
                KeycloakTokens.audiences(claims));
        var roles = claims.required("realm_access").required("roles");
        assertTrue(roles.valueStream().anyMatch(role -> role.asString().equals("STUDENT")));
        assertFalse(roles.valueStream().anyMatch(role -> role.asString().endsWith("_ADMIN")));
        assertFalse(claims.path("scope").asString().contains("student.eligibility.read"));
        return claims.required("sub").asString();
    }

    private static void serviceScopesRestricted(KeycloakTokens tokens) throws Exception {
        var claims = tokens.verifiedToken(tokens.service("enrollment", ENROLLMENT_CLIENT_SECRET,
                "student.eligibility.read"));
        assertEquals("enrollment", claims.required("azp").asString());
        assertEquals("student.eligibility.read", claims.required("scope").asString());
        assertEquals(Set.of("student"), KeycloakTokens.audiences(claims));
        assertFalse(KeycloakTokens.audiences(claims).contains("gateway"));
        assertEquals(400, tokens.service("enrollment", ENROLLMENT_CLIENT_SECRET,
                "billing.fee-policy.freeze").statusCode());
        assertEquals(401, tokens.service("enrollment", UUID.randomUUID().toString(),
                "student.eligibility.read").statusCode());
    }

    private GenericContainer<?> runtime(Network network, Path tls) {
        return keycloak(network, "runtime", RUNTIME_PASSWORD)
                .withEnv("KC_HOSTNAME", "https://sdu.local")
                .withCopyFileToContainer(MountableFile.forHostPath(tls), CONFIG + "/tls.p12")
                .withExposedPorts(8443)
                .waitingFor(Wait.forLogMessage(".*Listening on: https://.*\\n", 1)
                        .withStartupTimeout(Duration.ofMinutes(3)));
    }

    private Path tlsFixture() throws Exception {
        Path keystore = fixture.resolve("tls.p12");
        Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        Process generate = new ProcessBuilder(keytool.toString(),
                "-genkeypair", "-alias", "sdu", "-keyalg", "RSA", "-dname", "CN=localhost",
                "-ext", "SAN=dns:localhost", "-keystore", keystore.toString(),
                "-storepass", "fixture-tls-password", "-validity", "1").redirectErrorStream(true).start();
        String output = new String(generate.getInputStream().readAllBytes());
        assertEquals(0, generate.waitFor(), output);
        return keystore;
    }

    private PostgreSQLContainer<?> postgres(Network network) throws Exception {
        for (String owner : List.of("student", "catalog", "enrollment", "billing", "analytics",
                "integration", "legacy_accounting", "keycloak")) {
            for (String privilege : List.of("migration", "runtime")) {
                String password = switch (owner + "_" + privilege) {
                    case "keycloak_migration" -> MIGRATION_PASSWORD;
                    case "keycloak_runtime" -> RUNTIME_PASSWORD;
                    default -> UUID.randomUUID().toString();
                };
                Files.writeString(fixture.resolve(owner + "_" + privilege), password);
            }
        }
        return new PostgreSQLContainer<>(LockedImages.postgres())
                .withNetwork(network)
                .withNetworkAliases("postgres")
                .withDatabaseName("postgres")
                .withUsername("sdu_admin")
                .withPassword(UUID.randomUUID().toString())
                .withCopyFileToContainer(MountableFile.forHostPath(fixture), "/run/secrets/sdu-db")
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/sql/bootstrap.sh"), 0755),
                        "/docker-entrypoint-initdb.d/10-sdu-bootstrap.sh")
                .withEnv("SDU_DB_PASSWORD_DIR", "/run/secrets/sdu-db");
    }

    private void migrate(Network network, String studentPassword) {
        try (var migration = keycloak(network, "migration", MIGRATION_PASSWORD)
                .withEnv(importEnvironment(studentPassword))
                .waitingFor(Wait.forListeningPort())
                .withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofMinutes(3)))) {
            migration.start();
        }
    }

    private Map<String, String> importEnvironment(String studentPassword) {
        var environment = new HashMap<String, String>();
        environment.put("SDU_WEB_ORIGIN", "https://web.sdu.local");
        for (String service : List.of("STUDENT", "CATALOG", "ENROLLMENT", "BILLING", "ANALYTICS", "INTEGRATION")) {
            environment.put("SDU_" + service + "_CLIENT_SECRET",
                    service.equals("ENROLLMENT") ? ENROLLMENT_CLIENT_SECRET : UUID.randomUUID().toString());
        }
        for (String role : List.of("STUDENT", "ACADEMIC_ADMIN", "FINANCE_ADMIN", "SYSTEM_ADMIN")) {
            environment.put("SDU_" + role + "_SEED_PASSWORD",
                    role.equals("STUDENT") ? studentPassword : UUID.randomUUID().toString());
        }
        return environment;
    }

    private GenericContainer<?> keycloak(Network network, String mode, String password) {
        return new GenericContainer<>(KEYCLOAK)
                .withNetwork(network)
                .withEnv("KC_DB", "postgres")
                .withEnv("KC_DB_URL", "jdbc:postgresql://postgres:5432/keycloak_db")
                .withEnv("KC_DB_PASSWORD", password)
                .withEnv("KC_HTTPS_KEY_STORE_PASSWORD", "fixture-tls-password")
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/keycloak")), CONFIG)
                .withCreateContainerCmdModifier(command -> command.withEntrypoint("/bin/bash", CONFIG + "/keycloak.sh"))
                .withCommand(mode);
    }

    private static String jdbc(PostgreSQLContainer<?> postgres, String database) {
        return "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/" + database;
    }
}
