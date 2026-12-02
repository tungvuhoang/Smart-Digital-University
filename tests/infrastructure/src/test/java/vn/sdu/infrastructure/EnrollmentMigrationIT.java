package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

import static org.junit.jupiter.api.Assertions.*;

class EnrollmentMigrationIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final Path MIGRATIONS = ROOT.resolve("services/enrollment/src/main/resources/db/migration");
    private static final String HASH = "a".repeat(64);
    private static PostgreSQLContainer<?> postgres;
    private static Flyway flyway;

    @TempDir
    static Path secrets;

    @BeforeAll
    static void migrate() throws Exception {
        assertTrue(Files.isRegularFile(MIGRATIONS.resolve("V1__initial_schema.sql")), "Missing runtime Enrollment V1");
        for (String owner : List.of("student", "catalog", "enrollment", "billing", "analytics", "integration",
                "legacy_accounting", "keycloak")) {
            for (String access : List.of("runtime", "migration")) {
                Files.writeString(secrets.resolve(owner + "_" + access), UUID.randomUUID().toString());
            }
        }
        postgres = new PostgreSQLContainer<>(LockedImages.postgres()).withDatabaseName("postgres")
                .withUsername("sdu_admin").withPassword(UUID.randomUUID().toString())
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/sql/bootstrap.sh"), 0755),
                        "/docker-entrypoint-initdb.d/10-sdu-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(secrets), "/run/secrets/sdu-db")
                .withEnv("SDU_DB_PASSWORD_DIR", "/run/secrets/sdu-db");
        postgres.start();
        flyway = Flyway.configure().dataSource(url("enrollment_db"), "enrollment_migration",
                        secret("enrollment_migration"))
                .locations("filesystem:" + MIGRATIONS).failOnMissingLocations(true).validateMigrationNaming(true)
                .load();
        assertEquals(2, flyway.migrate().migrationsExecuted);
    }

    @AfterAll
    static void stop() {
        if (postgres != null) postgres.stop();
    }

    @Test
    void schemaAndIndexesMatch() throws Exception {
        flyway.validate();
        assertEquals(0, flyway.migrate().migrationsExecuted);
        assertEquals(-1, Files.mismatch(MIGRATIONS.resolve("V1__initial_schema.sql"),
                ROOT.resolve("reference-migrations/enrollment/V1__initial_schema.sql")));
        try (var db = runtime()) {
            assertEquals(List.of("audit_records", "catalog_projection", "catalog_schedule_projection", "dead_messages",
                    "enrollment_pair_state", "enrollment_terms", "idempotency_requests", "inbox_events",
                    "integrity_blocks", "outbox_events", "registrations", "seat_ledger", "student_term_state",
                    "term_manifest_sections"), strings(db, """
                    SELECT table_name FROM information_schema.tables WHERE table_schema='public'
                    ORDER BY table_name
                    """));
            assertEquals(List.of(
                    "CREATE INDEX ix_catalog_projection_term ON public.catalog_projection USING btree (term_id)",
                    "CREATE INDEX ix_reg_term_cursor ON public.registrations USING btree (term_id, registration_id)",
                    "CREATE UNIQUE INDEX uq_reg_active_course_term ON public.registrations USING btree "
                            + "(student_id, term_id, course_id) WHERE ((status)::text = 'ACTIVE'::text)",
                    "CREATE UNIQUE INDEX uq_reg_active_section ON public.registrations USING btree "
                            + "(student_id, section_id) WHERE ((status)::text = 'ACTIVE'::text)"),
                    strings(db, """
                            SELECT indexdef FROM pg_indexes WHERE schemaname='public'
                            AND indexname IN ('ix_catalog_projection_term','ix_reg_term_cursor',
                                'uq_reg_active_course_term','uq_reg_active_section')
                            ORDER BY indexname
                            """));
        }
    }

    @Test
    void checkSeatBounds() throws Exception {
        try (var db = runtime()) {
            UUID section = section(db, UUID.randomUUID(), UUID.randomUUID());
            assertState("23503", () -> execute(db, "INSERT INTO seat_ledger(section_id,capacity) VALUES (?,3)", section));
            assertState("23514", () -> execute(db,
                    "INSERT INTO seat_ledger(section_id,capacity,used_seats) VALUES (?,2,-1)", section));
            assertState("23514", () -> execute(db,
                    "INSERT INTO seat_ledger(section_id,capacity,used_seats) VALUES (?,2,3)", section));
            assertEquals(1, execute(db, "INSERT INTO seat_ledger(section_id,capacity) VALUES (?,2)", section));
            assertEquals(List.of("0"), strings(db, "SELECT used_seats FROM seat_ledger WHERE section_id=?", section));
            assertEquals(1, execute(db, "UPDATE seat_ledger SET used_seats=2 WHERE section_id=?", section));
        }
    }

    @Test
    void checkCreditBounds() throws Exception {
        try (var db = runtime()) {
            UUID term = term(db);
            UUID student = UUID.randomUUID();
            execute(db, "INSERT INTO student_term_state(student_id,term_id) VALUES (?,?)", student, term);
            assertState("23514", () -> execute(db,
                    "UPDATE student_term_state SET credits=-1 WHERE student_id=? AND term_id=?", student, term));
            assertState("23514", () -> execute(db,
                    "UPDATE student_term_state SET credits=25 WHERE student_id=? AND term_id=?", student, term));
            assertEquals(1, execute(db,
                    "UPDATE student_term_state SET credits=24 WHERE student_id=? AND term_id=?", student, term));
        }
    }

    @Test
    void partialActiveUnique() throws Exception {
        try (var db = runtime()) {
            UUID term = term(db);
            UUID course = UUID.randomUUID();
            UUID student = UUID.randomUUID();
            UUID first = section(db, term, course);
            UUID second = section(db, term, course);
            execute(db, "INSERT INTO student_term_state(student_id,term_id) VALUES (?,?)", student, term);
            UUID active = UUID.randomUUID();
            db.setAutoCommit(false);
            pair(db, student, first, active);
            register(db, active, student, term, first, course, 1);
            db.commit();
            db.setAutoCommit(true);
            assertTrue(assertState("23505", () ->
                    register(db, UUID.randomUUID(), student, term, first, course, 1)).getMessage()
                    .contains("uq_reg_active_"));

            db.setAutoCommit(false);
            UUID next = UUID.randomUUID();
            pair(db, student, second, next);
            assertTrue(assertState("23505", () -> register(db, next, student, term, second, course, 1))
                    .getMessage().contains("uq_reg_active_course_term"));
            db.rollback();

            execute(db, """
                    UPDATE registrations SET status='CANCELLED',version=2,cancelled_at=clock_timestamp(),
                    enrollment_pair_version=2 WHERE registration_id=?
                    """, active);
            execute(db, """
                    UPDATE enrollment_pair_state SET desired_status='UNENROLLED', pair_version=2
                    WHERE student_id=? AND section_id=?
                    """, student, first);
            execute(db, """
                    UPDATE enrollment_pair_state SET desired_status='ENROLLED', pair_version=3,latest_registration_id=?
                    WHERE student_id=? AND section_id=?
                    """, next, student, first);
            register(db, next, student, term, first, course, 3);
            db.commit();
            assertEquals(List.of(next.toString()), strings(db, """
                    SELECT registration_id FROM registrations WHERE term_id=? AND status='ACTIVE'
                    AND registration_id > CAST('00000000-0000-0000-0000-000000000000' AS uuid)
                    ORDER BY registration_id LIMIT 101
                    """, term));
        }
    }

    @Test
    void deferredPairFk() throws Exception {
        try (var db = runtime()) {
            UUID term = term(db);
            UUID student = UUID.randomUUID();
            UUID course = UUID.randomUUID();
            UUID section = section(db, term, course);
            UUID registration = UUID.randomUUID();
            execute(db, "INSERT INTO student_term_state(student_id,term_id) VALUES (?,?)", student, term);
            db.setAutoCommit(false);
            pair(db, student, section, registration);
            assertState("23503", db::commit);
            db.rollback();
            pair(db, student, section, registration);
            register(db, registration, student, term, section, course, 1);
            db.commit();
            assertEquals(List.of(registration.toString()), strings(db,
                    "SELECT latest_registration_id FROM enrollment_pair_state WHERE student_id=?", student));
        }
    }

    @Test
    void incompleteIdempotencyCannotCommit() throws Exception {
        try (var db = runtime()) {
            db.setAutoCommit(false);
            UUID statusMissing = claim(db);
            execute(db, "UPDATE idempotency_requests SET resource_id=? WHERE request_id=?", UUID.randomUUID(),
                    statusMissing);
            assertState("23514", db::commit);
            db.rollback();

            UUID resourceMissing = claim(db);
            execute(db, "UPDATE idempotency_requests SET response_status=201,response_body='{}' WHERE request_id=?",
                    resourceMissing);
            assertState("23514", db::commit);
            db.rollback();

            for (String invalid : List.of(
                    "response_status=201",
                    "response_status=201,response_body='null'",
                    "response_status=204,response_body='{}'",
                    "response_headers='[]'",
                    "response_headers='null'")) {
                UUID claim = claim(db);
                assertState("23514", () -> execute(db, "UPDATE idempotency_requests SET resource_id=?,"
                        + invalid + " WHERE request_id=?", UUID.randomUUID(), claim));
                db.rollback();
            }
            UUID complete = claim(db);
            execute(db, """
                    UPDATE idempotency_requests SET resource_id=?,response_status=201,response_body='{"ok":true}',
                        response_headers='{"ETag":"1"}' WHERE request_id=?
                    """, UUID.randomUUID(), complete);
            execute(db, "UPDATE idempotency_requests SET resource_id=?,response_status=204 WHERE request_id=?",
                    UUID.randomUUID(), claim(db));
            db.commit();
            assertEquals(List.of("1"), strings(db,
                    "SELECT response_headers->>'ETag' FROM idempotency_requests WHERE request_id=?", complete));
        }
    }

    @Test
    void snapshotNoCrossDb() throws Exception {
        assertState("42501", () -> connection("catalog_db", "enrollment_runtime").close());
        assertState("42501", () -> connection("enrollment_db", "catalog_runtime").close());
        try (var db = runtime()) {
            UUID term = UUID.randomUUID();
            UUID section = section(db, term, UUID.randomUUID());
            assertEquals(List.of(section.toString()), strings(db,
                    "SELECT section_id FROM catalog_projection WHERE term_id=? ORDER BY section_id", term));
            assertEquals(List.of(), strings(db, "SELECT term_id FROM enrollment_terms WHERE term_id=?", term));
            assertState("42501", () -> execute(db, "UPDATE catalog_projection SET capacity=3 WHERE section_id=?", section));
            assertState("42501", () -> execute(db, "DELETE FROM catalog_projection WHERE section_id=?", section));
            assertState("42501", () -> execute(db, "CREATE TABLE public.forbidden(id int)"));
            assertState("42501", () -> execute(db, "ALTER TABLE registrations ADD COLUMN forbidden int"));
            assertState("42501", () -> execute(db, "CREATE TEMP TABLE forbidden(id int)"));
        }
    }

    @Test
    void runtimeRetainsHistoryAndDeletesOnlyExpiredClaims() throws Exception {
        try (var db = runtime()) {
            db.setAutoCommit(false);
            UUID expired = claim(db);
            UUID future = claim(db);
            UUID permanent = claim(db);
            execute(db, """
                    UPDATE idempotency_requests SET resource_id=?,response_status=204,
                    created_at=clock_timestamp()-interval '2 days', expires_at=clock_timestamp()-interval '1 day'
                    WHERE request_id=?
                    """, UUID.randomUUID(), expired);
            execute(db, """
                    UPDATE idempotency_requests SET resource_id=?,response_status=204,
                    expires_at=clock_timestamp()+interval '1 day' WHERE request_id=?
                    """, UUID.randomUUID(), future);
            execute(db, "UPDATE idempotency_requests SET resource_id=?,response_status=204 WHERE request_id=?",
                    UUID.randomUUID(), permanent);
            db.commit();
            db.setAutoCommit(true);
            assertEquals(1, execute(db, "DELETE FROM idempotency_requests WHERE request_id=?", expired));
            assertEquals(0, execute(db, "DELETE FROM idempotency_requests WHERE request_id IN (?,?)", future, permanent));
            for (String table : List.of("registrations", "outbox_events", "inbox_events", "audit_records",
                    "integrity_blocks", "dead_messages", "term_manifest_sections", "catalog_schedule_projection")) {
                assertState("42501", () -> execute(db, "DELETE FROM " + table + " WHERE false"));
            }
        }
    }

    private static UUID term(Connection db) throws SQLException {
        UUID term = UUID.randomUUID();
        execute(db, """
                INSERT INTO enrollment_terms(term_id,lifecycle_status,lifecycle_version,manifest_version,manifest_hash,
                    registration_open_at,registration_close_at,payment_due_at,fee_policy_id,unit_price_vnd,
                    expected_section_count)
                VALUES (?,'PREPARING',1,1,?,clock_timestamp(),clock_timestamp()+interval '1 day',
                    clock_timestamp()+interval '2 days',?,450000,1)
                """, term, HASH, UUID.randomUUID());
        return term;
    }

    private static UUID section(Connection db, UUID term, UUID course) throws SQLException {
        UUID section = UUID.randomUUID();
        execute(db, """
                INSERT INTO catalog_projection(section_id,term_id,course_id,section_code,course_code,course_name,
                    credits,capacity,snapshot_version,snapshot_hash,published_at)
                VALUES (?,?,?,'S','C','Course',3,2,1,?,clock_timestamp())
                """, section, term, course, HASH);
        return section;
    }

    private static void pair(Connection db, UUID student, UUID section, UUID registration) throws SQLException {
        execute(db, """
                INSERT INTO enrollment_pair_state(student_id,section_id,pair_version,desired_status,latest_registration_id)
                VALUES (?,?,1,'ENROLLED',?)
                """, student, section, registration);
    }

    private static void register(Connection db, UUID id, UUID student, UUID term, UUID section, UUID course,
                                 long pairVersion) throws SQLException {
        execute(db, """
                INSERT INTO registrations(registration_id,student_id,term_id,section_id,course_id,course_code,credits,
                    status,version,enrollment_pair_version,student_status_version,eligibility_checked_at,registered_at)
                VALUES (?,?,?,?,?,'C',3,'ACTIVE',1,?,1,clock_timestamp(),clock_timestamp())
                """, id, student, term, section, course, pairVersion);
    }

    private static UUID claim(Connection db) throws SQLException {
        UUID id = UUID.randomUUID();
        execute(db, """
                INSERT INTO idempotency_requests(request_id,principal_issuer,principal_subject,http_method,
                    resource_path,idempotency_key,request_hash)
                VALUES (?,'issuer','subject','POST','/api/v1/registrations',?,?)
                """, id, id.toString(), HASH);
        return id;
    }

    private static SQLException assertState(String state, org.junit.jupiter.api.function.Executable action) {
        var failure = assertThrows(SQLException.class, action);
        assertEquals(state, failure.getSQLState(), failure::getMessage);
        return failure;
    }

    private static List<String> strings(Connection db, String query, Object... args) throws SQLException {
        var result = new ArrayList<String>();
        try (var sql = db.prepareStatement(query)) {
            bind(sql, args);
            try (var rows = sql.executeQuery()) {
                while (rows.next()) result.add(rows.getString(1));
            }
        }
        return result;
    }

    private static int execute(Connection db, String query, Object... args) throws SQLException {
        try (var sql = db.prepareStatement(query)) {
            bind(sql, args);
            return sql.executeUpdate();
        }
    }

    private static void bind(java.sql.PreparedStatement sql, Object[] args) throws SQLException {
        for (int i = 0; i < args.length; i++) sql.setObject(i + 1, args[i]);
    }

    private static Connection runtime() throws Exception {
        return connection("enrollment_db", "enrollment_runtime");
    }

    private static Connection connection(String database, String role) throws Exception {
        return DriverManager.getConnection(url(database), role, secret(role));
    }

    private static String secret(String role) throws Exception {
        return Files.readString(secrets.resolve(role));
    }

    private static String url(String database) {
        return "jdbc:postgresql://%s:%d/%s?connectTimeout=3".formatted(
                postgres.getHost(), postgres.getMappedPort(5432), database);
    }
}
