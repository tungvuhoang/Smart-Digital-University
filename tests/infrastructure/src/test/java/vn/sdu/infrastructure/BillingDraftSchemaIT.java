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

class BillingDraftSchemaIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final Path MIGRATIONS = ROOT.resolve("services/billing/src/main/resources/db/migration");
    private static final String V2 = "V2__billing_draft.sql";

    @TempDir
    Path secrets;

    @Test
    void upgradesV1AndPreservesFrozenPolicyAndAuditPrivileges() throws Exception {
        try (var postgres = postgres()) {
            postgres.start();
            Path v1 = Files.createDirectory(secrets.resolve("v1"));
            for (String file : List.of("V1__initial_schema.sql", "afterMigrate__runtime_grants.sql")) {
                Files.copy(MIGRATIONS.resolve(file), v1.resolve(file));
            }
            var initial = flyway(postgres, v1);
            assertEquals(1, initial.migrate().migrationsExecuted);
            initial.validate();
            UUID term = UUID.randomUUID();
            UUID policy = UUID.randomUUID();
            UUID audit = UUID.randomUUID();
            try (var db = connect(postgres, "billing_db", "billing_runtime")) {
                insertPolicy(db, term, policy);
                assertEquals(1, execute(db, """
                        INSERT INTO audit_records(audit_id,actor_issuer,actor_subject,action,resource_id,correlation_id,outcome)
                        VALUES (?,'fixture','finance','FEE_POLICY_FREEZE',?,?,'SUCCESS')
                        """, audit, policy, UUID.randomUUID()));
            }
            assertMigrated(postgres, 1);
            try (var db = connect(postgres, "billing_db", "billing_migration")) {
                assertEquals(1, count(db, """
                        SELECT count(*) FROM term_fee_policies WHERE fee_policy_id=? AND term_id=?
                        AND status='FROZEN' AND version=1 AND unit_price_vnd=450000
                        """, policy, term));
                assertEquals(1, count(db, "SELECT count(*) FROM audit_records WHERE audit_id=? AND resource_id=?", audit, policy));
            }
            try (var db = connect(postgres, "billing_db", "billing_runtime")) {
                assertState("23514", () -> execute(db, "UPDATE term_fee_policies SET unit_price_vnd=1 WHERE fee_policy_id=?", policy));
                assertState("42501", () -> execute(db, "DELETE FROM term_fee_policies WHERE fee_policy_id=?", policy));
                assertState("42501", () -> execute(db, "DELETE FROM audit_records WHERE audit_id=?", audit));
            }
        }
    }

    @Test
    void freshSchemaEnforcesInvoiceBoundsAndRuntimeIsolation() throws Exception {
        try (var postgres = postgres()) {
            postgres.start();
            assertMigrated(postgres, 2);
            assertEquals(-1, Files.mismatch(MIGRATIONS.resolve(V2), ROOT.resolve("reference-migrations/billing").resolve(V2)));
            assertState("42501", () -> connect(postgres, "enrollment_db", "billing_runtime").close());
            try (var db = connect(postgres, "billing_db", "billing_runtime")) {
                UUID student = UUID.randomUUID();
                UUID term = UUID.randomUUID();
                UUID policy = UUID.randomUUID();
                UUID invoice = UUID.randomUUID();
                UUID registration = UUID.randomUUID();
                insertPolicy(db, term, policy);
                execute(db, """
                        INSERT INTO billing_term_state(term_id,registration_status,registration_version,payment_due_at,lifecycle_data)
                        VALUES (?,'OPEN',3,'2026-12-31T00:00:00Z','{"status":"OPEN","termVersion":3}')
                        """, term);
                assertState("23514", () -> insertInvoice(db, UUID.randomUUID(), student, term, policy, -1));
                assertState("23514", () -> insertInvoice(db, UUID.randomUUID(), student, term, policy, 25));
                assertEquals(0, count(db, "SELECT count(*) FROM enrollment_projection"));
                assertEquals(1, insertInvoice(db, invoice, student, term, policy, 24));
                assertState("23505", () -> insertInvoice(db, UUID.randomUUID(), student, term, policy, 0));
                assertState("23514", () -> insertLine(db, invoice, registration, policy, 2, 450000, 899999));
                assertState("23514", () -> insertLine(db, invoice, registration, policy, 2, Long.MAX_VALUE, 1));
                assertEquals(1, insertLine(db, invoice, registration, policy, 2, 450000, 900000));
                assertState("23505", () -> insertLine(db, invoice, registration, policy, 2, 450000, 900000));
                assertEquals(1, execute(db, "DELETE FROM invoice_lines WHERE invoice_id=?", invoice));
                assertEquals(1, execute(db, "INSERT INTO draft_reconciliation_pending(term_id,student_id) VALUES (?,?)", term, student));
                assertState("23505", () -> execute(db, "INSERT INTO draft_reconciliation_pending(term_id,student_id) VALUES (?,?)", term, student));
                assertEquals(1, execute(db, "DELETE FROM draft_reconciliation_pending WHERE term_id=? AND student_id=?", term, student));
                assertState("42501", () -> execute(db, "DELETE FROM invoices WHERE invoice_id=?", invoice));
                assertState("42501", () -> execute(db, "DELETE FROM inbox_events"));
                assertState("42501", () -> execute(db, "DELETE FROM enrollment_projection"));
                assertState("42501", () -> execute(db, "CREATE TABLE prohibited(id int)"));
            }
        }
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

    private static void insertPolicy(Connection db, UUID term, UUID policy) throws SQLException {
        execute(db, """
                INSERT INTO term_fee_policies(fee_policy_id,term_id,unit_price_vnd,currency,status,version,frozen_at)
                VALUES (?, ?, 450000,'VND','FROZEN',1,clock_timestamp())
                """, policy, term);
    }

    private static int insertInvoice(Connection db, UUID invoice, UUID student, UUID term, UUID policy, int credits) throws SQLException {
        return execute(db, """
                INSERT INTO invoices(invoice_id,student_id,term_id,fee_policy_id,status,total_credits,amount_vnd,currency,due_at,version)
                VALUES (?,?,?,?,'DRAFT',?,0,'VND','2026-12-31T00:00:00Z',1)
                """, invoice, student, term, policy, credits);
    }

    private static int insertLine(Connection db, UUID invoice, UUID registration, UUID policy, int credits, long unit, long amount)
            throws SQLException {
        return execute(db, """
                INSERT INTO invoice_lines(invoice_line_id,invoice_id,registration_id,section_id,course_id,course_code,credits,
                    fee_policy_id,unit_price_vnd,line_amount_vnd) VALUES (?,?,?,?,?,'DBI101',?,?,?,?)
                """, UUID.randomUUID(), invoice, registration, UUID.randomUUID(), UUID.randomUUID(), credits, policy, unit, amount);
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
