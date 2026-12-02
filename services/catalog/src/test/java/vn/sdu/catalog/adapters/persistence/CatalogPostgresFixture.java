package vn.sdu.catalog.adapters.persistence;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import static org.junit.jupiter.api.Assertions.assertEquals;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class CatalogPostgresFixture {
    static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private PostgreSQLContainer<?> postgres;
    Flyway flyway;
    JdbcTemplate runtime;

    @BeforeAll
    void startDatabase(@TempDir Path secrets) throws Exception {
        for (String owner : List.of("student", "catalog", "enrollment", "billing", "analytics",
                "integration", "legacy_accounting", "keycloak")) {
            for (String access : List.of("migration", "runtime")) {
                Files.writeString(secrets.resolve(owner + "_" + access), UUID.randomUUID().toString());
            }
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
        String url = "jdbc:postgresql://%s:%d/catalog_db".formatted(postgres.getHost(), postgres.getMappedPort(5432));
        flyway = Flyway.configure().dataSource(url, "catalog_migration",
                        Files.readString(secrets.resolve("catalog_migration")))
                .locations("classpath:db/migration").failOnMissingLocations(true)
                .validateMigrationNaming(true).load();
        assertEquals(1, flyway.migrate().migrationsExecuted);
        runtime = new JdbcTemplate(new DriverManagerDataSource(url, "catalog_runtime",
                Files.readString(secrets.resolve("catalog_runtime"))));
    }

    @AfterAll
    void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }
}
