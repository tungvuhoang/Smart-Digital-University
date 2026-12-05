package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseIsolationIT {
    private static final List<String> OWNERS = List.of(
            "student", "catalog", "enrollment", "billing", "analytics", "integration",
            "legacy_accounting", "keycloak");
    private static final Map<String, String> PASSWORDS = new LinkedHashMap<>();
    private static final String BOOTSTRAP = "/docker-entrypoint-initdb.d/10-sdu-bootstrap.sh";
    private static final String ADMIN = "sdu_admin";
    private static final String ADMIN_PASSWORD = UUID.randomUUID().toString();
    private static PostgreSQLContainer<?> postgres;

    @TempDir
    static Path secrets;

    @BeforeAll
    static void startPostgres() throws Exception {
        for (String owner : OWNERS) {
            for (String privilege : List.of("migration", "runtime")) {
                String role = owner + "_" + privilege;
                String password = UUID.randomUUID().toString();
                PASSWORDS.put(role, password);
                Files.writeString(secrets.resolve(role), password);
            }
        }
        postgres = isolatedPostgres();
        postgres.start();
    }

    private static PostgreSQLContainer<?> isolatedPostgres() {
        Path script = Path.of(System.getProperty("sdu.repository.root"), "infra/sql/bootstrap.sh");
        return new PostgreSQLContainer<>(LockedImages.postgres())
                .withDatabaseName("postgres")
                .withUsername(ADMIN)
                .withPassword(ADMIN_PASSWORD)
                .withCopyFileToContainer(MountableFile.forHostPath(script, 0755), BOOTSTRAP)
                .withCopyFileToContainer(MountableFile.forHostPath(secrets), "/run/secrets/sdu-db")
                .withEnv("SDU_DB_PASSWORD_DIR", "/run/secrets/sdu-db");
    }

    @AfterAll
    static void stopPostgres() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Test
    void runtimeCannotConnectOtherDb() throws Exception {
        for (String owner : OWNERS) {
            String role = owner + "_runtime";
            try (var own = connect(owner + "_db", role)) {
                assertTrue(own.isValid(2));
            }
            for (String other : OWNERS) {
                if (!owner.equals(other)) {
                    SQLException denied = assertThrows(SQLException.class, () -> connect(other + "_db", role));
                    assertEquals("42501", denied.getSQLState(), role + " → " + other);
                }
            }
            assertEquals("42501", assertThrows(SQLException.class,
                    () -> connect("postgres", role)).getSQLState());
        }
    }

    @Test
    void runtimeCannotCreateTable() throws Exception {
        for (String owner : OWNERS) {
            String database = owner + "_db";
            try (var runtime = connect(database, owner + "_runtime");
                 var statement = runtime.createStatement()) {
                assertEquals("42501", assertThrows(SQLException.class,
                        () -> statement.execute("CREATE TABLE public.forbidden_table(id int)")).getSQLState());
                assertEquals("42501", assertThrows(SQLException.class,
                        () -> statement.execute("CREATE SCHEMA forbidden_schema")).getSQLState());
                assertEquals("42501", assertThrows(SQLException.class,
                        () -> statement.execute("CREATE TEMP TABLE forbidden_temp(id int)")).getSQLState());
                try (var roles = statement.executeQuery("""
                        SELECT rolsuper, rolcreatedb, rolcreaterole, rolreplication, rolbypassrls
                        FROM pg_roles WHERE rolname = current_user
                        """)) {
                    assertTrue(roles.next());
                    for (int i = 1; i <= 5; i++) {
                        assertFalse(roles.getBoolean(i));
                    }
                }
            }
        }
    }

    @Test
    void flywayMigratesAndValidatesReferenceSchemas() throws Exception {
        Path root = Path.of(System.getProperty("sdu.repository.root"));
        try (var clean = isolatedPostgres()) {
            clean.start();
            for (String owner : List.of("student", "catalog", "enrollment", "billing")) {
                String role = owner + "_migration";
                Path reference = root.resolve("reference-migrations").resolve(owner);
                var flyway = Flyway.configure()
                        .dataSource(jdbcUrl(clean, owner + "_db"), role, PASSWORDS.get(role))
                        .locations("filesystem:" + reference.toAbsolutePath().normalize())
                        .failOnMissingLocations(true)
                        .validateMigrationNaming(true)
                        .cleanDisabled(true)
                        .load();
                int migrations = switch (owner) {
                    case "billing" -> 5;
                    case "catalog", "enrollment" -> 2;
                    default -> 1;
                };
                assertEquals(migrations, flyway.migrate().migrationsExecuted, owner);
                flyway.validate();
                assertEquals(0, flyway.migrate().migrationsExecuted, owner);
            }
        }
    }

    @Test
    void bootstrapIsIdempotent() throws Exception {
        try (var migration = connect("student_db", "student_migration");
             var statement = migration.createStatement()) {
            statement.execute("CREATE TABLE public.bootstrap_probe(id uuid PRIMARY KEY)");
            UUID marker = UUID.randomUUID();
            try (var insert = migration.prepareStatement("INSERT INTO public.bootstrap_probe VALUES (?)")) {
                insert.setObject(1, marker);
                insert.executeUpdate();
            }
            var objectsBefore = identities();
            assertEquals(24, objectsBefore.size());

            var rerun = postgres.execInContainer("bash", BOOTSTRAP);
            assertEquals(0, rerun.getExitCode(), "Second bootstrap must succeed");
            assertEquals(objectsBefore, identities());
            try (var result = statement.executeQuery("SELECT id FROM public.bootstrap_probe")) {
                assertTrue(result.next());
                assertEquals(marker, result.getObject("id", UUID.class));
                assertFalse(result.next());
            }
        }
    }

    private static Map<String, Long> identities() throws SQLException {
        var result = new LinkedHashMap<String, Long>();
        try (var admin = connect("postgres", ADMIN);
             var statement = admin.createStatement();
             var rows = statement.executeQuery("""
                     SELECT datname AS name, oid FROM pg_database WHERE right(datname, 3) = '_db'
                     UNION ALL
                     SELECT rolname AS name, oid FROM pg_roles
                     WHERE right(rolname, 10) = '_migration' OR right(rolname, 8) = '_runtime'
                     """)) {
            while (rows.next()) {
                result.put(rows.getString("name"), rows.getLong("oid"));
            }
        }
        return result;
    }

    private static Connection connect(String database, String user) throws SQLException {
        String password = ADMIN.equals(user) ? ADMIN_PASSWORD : PASSWORDS.get(user);
        return DriverManager.getConnection(jdbcUrl(postgres, database), user, password);
    }

    private static String jdbcUrl(PostgreSQLContainer<?> instance, String database) {
        return "jdbc:postgresql://" + instance.getHost() + ":" + instance.getMappedPort(5432)
                + "/" + database + "?connectTimeout=3";
    }
}
