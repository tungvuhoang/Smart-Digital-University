package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

import static org.junit.jupiter.api.Assertions.*;

class BillingFinalizationSchemaIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final Path MIGRATIONS = ROOT.resolve("services/billing/src/main/resources/db/migration");
    private static final String V3 = "V3__billing_finalization.sql";

    @TempDir
    Path secrets;

    @Test
    void upgradesDraftSchemaAndEnforcesFinalizationIntegrity() throws Exception {
        try (var postgres = postgres()) {
            postgres.start();
            Path v2 = Files.createDirectory(secrets.resolve("v2"));
            for (String migration : List.of("V1__initial_schema.sql", "V2__billing_draft.sql", "afterMigrate__runtime_grants.sql")) {
                Files.copy(MIGRATIONS.resolve(migration), v2.resolve(migration));
            }
            var draftSchema = flyway(postgres, v2);
            assertEquals(2, draftSchema.migrate().migrationsExecuted);
            draftSchema.validate();
            UUID term = UUID.randomUUID();
            UUID closure = UUID.randomUUID();
            try (var db = connect(postgres, "billing_db", "billing_runtime")) {
                insertTerm(db, term, closure);
            }

            assertMigrated(postgres, 3);
            assertEquals(-1, Files.mismatch(MIGRATIONS.resolve(V3), ROOT.resolve("reference-migrations/billing").resolve(V3)));
            for (String migration : List.of("V4__billing_outbox.sql", "V5__billing_invoice_issuance.sql")) {
                assertEquals(-1, Files.mismatch(MIGRATIONS.resolve(migration),
                        ROOT.resolve("reference-migrations/billing").resolve(migration)));
            }
            assertState("42501", () -> connect(postgres, "enrollment_db", "billing_runtime").close());

            UUID run = UUID.randomUUID();
            UUID student = UUID.randomUUID();
            UUID registration = UUID.randomUUID();
            UUID otherTerm = UUID.randomUUID();
            UUID otherClosure = UUID.randomUUID();
            try (var db = connect(postgres, "billing_db", "billing_runtime")) {
                insertTerm(db, otherTerm, otherClosure);
                assertEquals(1, insertRun(db, run, term, closure));
                assertState("23505", () -> insertRun(db, UUID.randomUUID(), term, UUID.randomUUID()));
                assertState("23505", () -> insertRun(db, UUID.randomUUID(), otherTerm, closure));
                assertEquals(1, insertRun(db, UUID.randomUUID(), otherTerm, otherClosure));
                assertState("23514", () -> execute(db, """
                        UPDATE billing_finalization_runs SET loaded_registration_count=2 WHERE run_id=?
                        """, run));
                assertState("23514", () -> execute(db, """
                        UPDATE billing_finalization_runs SET snapshot_cursor='' WHERE run_id=?
                        """, run));
                assertState("22001", () -> execute(db, """
                        UPDATE billing_finalization_runs SET snapshot_cursor=? WHERE run_id=?
                        """, "a".repeat(501), run));
                assertState("23514", () -> execute(db, """
                        UPDATE billing_finalization_runs SET status='SNAPSHOT_VERIFIED' WHERE run_id=?
                        """, run));
                assertState("23503", () -> insertSnapshot(db, closure, registration, student, otherTerm));
                assertEquals(1, insertSnapshot(db, closure, registration, student, term));
                assertState("23505", () -> insertSnapshot(db, closure, registration, student, term));
                assertEquals(1, insertSnapshot(db, otherClosure, registration, student, otherTerm));
                assertState("23503", () -> insertStudent(db, UUID.randomUUID(), student));
                assertEquals(1, insertStudent(db, run, student));
                assertState("23505", () -> insertStudent(db, run, student));
                assertState("42501", () -> execute(db, "UPDATE final_registration_snapshot SET credits=3"));
                assertState("42501", () -> execute(db, "DELETE FROM final_registration_snapshot"));
                assertState("42501", () -> execute(db, "DELETE FROM billing_finalization_runs"));
                assertState("42501", () -> execute(db, "DELETE FROM finalization_students"));
                assertEquals(1, execute(db, """
                        UPDATE billing_finalization_runs
                        SET status='SNAPSHOT_VERIFIED',loaded_registration_count=1 WHERE run_id=?
                        """, run));
                assertEquals(1, execute(db, """
                        UPDATE billing_term_state SET snapshot_status='VERIFIED' WHERE term_id=?
                        """, term));
                assertState("23514", () -> insertSnapshot(db, closure, UUID.randomUUID(), student, term));
                assertState("23514", () -> execute(db, """
                        UPDATE billing_term_state SET snapshot_status='LOADING' WHERE term_id=?
                        """, term));
                assertEquals(1, count(db, "SELECT count(*) FROM final_registration_snapshot WHERE closure_id=?", closure));
            }
            try (var db = connect(postgres, "billing_db", "billing_migration")) {
                assertState("23514", () -> execute(db, "UPDATE final_registration_snapshot SET credits=4 WHERE closure_id=?", closure));
                assertState("23514", () -> execute(db, "DELETE FROM final_registration_snapshot WHERE closure_id=?", closure));
            }
        }
    }

    private static void insertTerm(Connection db, UUID term, UUID closure) throws SQLException {
        execute(db, """
                INSERT INTO billing_term_state(term_id,registration_status,registration_version,closure_id,payment_due_at,lifecycle_data)
                VALUES (?,'CLOSED',4,?,'2026-12-31T00:00:00Z','{}')
                """, term, closure);
    }

    private static int insertRun(Connection db, UUID run, UUID term, UUID closure) throws SQLException {
        return execute(db, """
                INSERT INTO billing_finalization_runs(run_id,term_id,closure_id,status,expected_registration_count,expected_snapshot_hash,requested_by)
                VALUES (?,?,?,'PENDING',1,?,'finance')
                """, run, term, closure, "a".repeat(64));
    }

    private static int insertSnapshot(Connection db, UUID closure, UUID registration, UUID student, UUID term) throws SQLException {
        return execute(db, """
                INSERT INTO final_registration_snapshot(closure_id,registration_id,student_id,term_id,section_id,course_id,course_code,credits)
                VALUES (?,?,?,?,?,?,'DBI101',2)
                """, closure, registration, student, term, UUID.randomUUID(), UUID.randomUUID());
    }

    private static int insertStudent(Connection db, UUID run, UUID student) throws SQLException {
        return execute(db, """
                INSERT INTO finalization_students(run_id,student_id,status) VALUES (?,?,'PENDING')
                """, run, student);
    }

    private PostgreSQLContainer<?> postgres() throws Exception {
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

    private void assertMigrated(PostgreSQLContainer<?> postgres, int expected) throws Exception {
        var flyway = flyway(postgres, MIGRATIONS);
        assertEquals(expected, flyway.migrate().migrationsExecuted);
        flyway.validate();
        assertEquals(0, flyway.migrate().migrationsExecuted);
    }

    private Flyway flyway(PostgreSQLContainer<?> postgres, Path migrations) throws Exception {
        return Flyway.configure().dataSource(url(postgres, "billing_db"), "billing_migration", secret("billing_migration"))
                .locations("filesystem:" + migrations).failOnMissingLocations(true).validateMigrationNaming(true).load();
    }

    private Connection connect(PostgreSQLContainer<?> postgres, String database, String role) throws Exception {
        return DriverManager.getConnection(url(postgres, database), role, secret(role));
    }

    private String secret(String role) throws Exception {
        return Files.readString(secrets.resolve(role));
    }

    private static String url(PostgreSQLContainer<?> postgres, String database) {
        return "jdbc:postgresql://%s:%d/%s".formatted(postgres.getHost(), postgres.getMappedPort(5432), database);
    }

    private static int execute(Connection db, String sql, Object... arguments) throws SQLException {
        try (var statement = db.prepareStatement(sql)) {
            for (int i = 0; i < arguments.length; i++) statement.setObject(i + 1, arguments[i]);
            return statement.executeUpdate();
        }
    }

    private static int count(Connection db, String sql, Object... arguments) throws SQLException {
        try (var statement = db.prepareStatement(sql)) {
            for (int i = 0; i < arguments.length; i++) statement.setObject(i + 1, arguments[i]);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getInt(1);
            }
        }
    }

    private static void assertState(String state, org.junit.jupiter.api.function.Executable action) {
        assertEquals(state, assertThrows(SQLException.class, action).getSQLState());
    }
}
