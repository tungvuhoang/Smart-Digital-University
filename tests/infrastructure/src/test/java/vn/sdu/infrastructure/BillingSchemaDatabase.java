package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

final class BillingSchemaDatabase {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private final Path secrets;

    BillingSchemaDatabase(Path secrets) {
        this.secrets = secrets;
    }

    PostgreSQLContainer<?> postgres() throws Exception {
        for (String owner : List.of("student", "catalog", "enrollment", "billing", "analytics", "integration",
                "legacy_accounting", "keycloak")) {
            for (String access : List.of("runtime", "migration")) {
                Files.writeString(secrets.resolve(owner + "_" + access), UUID.randomUUID().toString());
            }
        }
        return new PostgreSQLContainer<>(LockedImages.postgres()).withDatabaseName("postgres")
                .withUsername("sdu_admin").withPassword(UUID.randomUUID().toString())
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/sql/bootstrap.sh"), 0755),
                        "/docker-entrypoint-initdb.d/10-sdu-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(secrets), "/run/secrets/sdu-db")
                .withEnv("SDU_DB_PASSWORD_DIR", "/run/secrets/sdu-db");
    }

    Flyway flyway(PostgreSQLContainer<?> postgres, Path migrations, String target) throws Exception {
        return Flyway.configure().dataSource(url(postgres, "billing_db"), "billing_migration", secret("billing_migration"))
                .locations("filesystem:" + migrations).target(target).failOnMissingLocations(true).validateMigrationNaming(true).load();
    }

    Connection connect(PostgreSQLContainer<?> postgres, String database, String role) throws Exception {
        return DriverManager.getConnection(url(postgres, database), role, secret(role));
    }

    private String secret(String role) throws Exception {
        return Files.readString(secrets.resolve(role));
    }

    private static String url(PostgreSQLContainer<?> postgres, String database) {
        return "jdbc:postgresql://%s:%d/%s".formatted(postgres.getHost(), postgres.getMappedPort(5432), database);
    }

}
