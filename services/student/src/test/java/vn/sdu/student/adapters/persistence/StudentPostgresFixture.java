package vn.sdu.student.adapters.persistence;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import static org.junit.jupiter.api.Assertions.assertEquals;

abstract class StudentPostgresFixture {
    static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static PostgreSQLContainer<?> postgres;
    static JdbcTemplate runtime;
    static JdbcTemplate owner;
    static Flyway flyway;

    @TempDir
    static Path secrets;

    @BeforeAll
    static void startDatabase() throws Exception {
        for (String role : new String[]{"student", "catalog", "enrollment", "billing",
                "analytics", "integration", "legacy_accounting", "keycloak"}) {
            Files.writeString(secrets.resolve(role + "_migration"), UUID.randomUUID().toString());
            Files.writeString(secrets.resolve(role + "_runtime"), UUID.randomUUID().toString());
        }
        var image = DockerImageName.parse(System.getProperty("sdu.postgres.image"))
                .asCompatibleSubstituteFor("postgres");
        postgres = new PostgreSQLContainer<>(image)
                .withDatabaseName("postgres")
                .withUsername("sdu_admin")
                .withPassword(UUID.randomUUID().toString())
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/sql/bootstrap.sh"), 0755),
                        "/docker-entrypoint-initdb.d/10-sdu-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(secrets), "/run/secrets/sdu-db")
                .withEnv("SDU_DB_PASSWORD_DIR", "/run/secrets/sdu-db");
        postgres.start();
        String url = "jdbc:postgresql://%s:%d/student_db".formatted(postgres.getHost(), postgres.getMappedPort(5432));
        var migrationDataSource = new DriverManagerDataSource(url, "student_migration",
                Files.readString(secrets.resolve("student_migration")));
        owner = new JdbcTemplate(migrationDataSource);
        flyway = Flyway.configure()
                .dataSource(migrationDataSource)
                .locations("classpath:db/migration")
                .failOnMissingLocations(true)
                .validateMigrationNaming(true)
                .load();
        assertEquals(1, flyway.migrate().migrationsExecuted);
        runtime = new JdbcTemplate(new DriverManagerDataSource(url, "student_runtime",
                Files.readString(secrets.resolve("student_runtime"))));
    }

    @AfterAll
    static void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }
}
