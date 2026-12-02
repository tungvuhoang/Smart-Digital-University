package vn.sdu.catalog.adapters.persistence;

import java.nio.file.Files;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CatalogMigrationIT extends CatalogPostgresFixture {
    private static final OffsetDateTime OPEN = OffsetDateTime.parse("2027-01-01T00:00:00Z");
    private static final OffsetDateTime CLOSE = OPEN.plusDays(1);
    private static final OffsetDateTime DUE = CLOSE.plusDays(1);
    private static final String HASH = "a".repeat(64);

    @Test
    void validates() throws Exception {
        flyway.validate();
        assertEquals(0, flyway.migrate().migrationsExecuted);
        var reference = ROOT.resolve("reference-migrations/catalog/V1__initial_schema.sql");
        var migration = ROOT.resolve("services/catalog/src/main/resources/db/migration/V1__initial_schema.sql");
        assertEquals(-1L, Files.mismatch(reference, migration));
        assertEquals(List.of("audit_records", "courses", "dead_messages", "idempotency_requests", "inbox_events",
                        "outbox_events", "preparation_jobs", "section_schedule_slots", "sections", "terms"),
                runtime.queryForList("""
                        SELECT table_name FROM information_schema.tables
                        WHERE table_schema = 'public' AND table_type = 'BASE TABLE' ORDER BY table_name
                        """, String.class));
        assertEquals(30, runtime.queryForObject("""
                SELECT character_maximum_length FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'preparation_jobs' AND column_name = 'status'
                """, Integer.class));
        assertState("42501", () -> runtime.execute("CREATE TABLE public.runtime_probe (id int)"));
        assertState("42501", () -> runtime.update("DELETE FROM terms WHERE term_id = ?", UUID.randomUUID()));
    }

    @Test
    void invalidDateRejected() {
        assertState("23514", () -> term(UUID.randomUUID().toString(), CLOSE, OPEN, DUE));
        assertState("23514", () -> term(UUID.randomUUID().toString(), OPEN, CLOSE, CLOSE));
        var section = section(term(), course(UUID.randomUUID().toString()));
        assertState("23514", () -> slot(section, 8, "09:00", "10:00"));
        assertState("23514", () -> slot(section, 1, "23:00", "01:00"));
    }

    @Test
    void duplicateCodesRejected() {
        String code = UUID.randomUUID().toString();
        var term = term(code, OPEN, CLOSE, DUE);
        var course = course(code);
        assertState("23505", () -> term(code, OPEN, CLOSE, DUE));
        assertState("23505", () -> course(code));
        section(term, course);
        assertState("23505", () -> section(term, course));
        assertState("23514", () -> section(UUID.randomUUID(), course));
        assertState("23503", () -> section(term(), UUID.randomUUID()));
    }

    @Test
    void frozenGuard() {
        var term = term();
        var course = course(UUID.randomUUID().toString());
        var section = section(term, course);
        var slot = slot(section, 1, "09:00", "10:00");
        runtime.update("""
                UPDATE sections SET publication_status = 'PUBLISHED', snapshot_hash = ?,
                                    published_at = clock_timestamp() WHERE section_id = ?
                """, HASH, section);
        assertState("23514", () -> runtime.update("UPDATE sections SET capacity = 2 WHERE section_id = ?", section));
        assertState("23514", () -> runtime.update("DELETE FROM section_schedule_slots WHERE slot_id = ?", slot));
        assertState("23514", () -> slot(section, 2, "09:00", "10:00"));
        assertState("23514", () -> runtime.update("UPDATE courses SET code = 'CHANGED' WHERE course_id = ?", course));
        prepareTerm(term);
        assertState("23514", () -> runtime.update("UPDATE terms SET name = 'CHANGED' WHERE term_id = ?", term));
        assertState("23514", () -> section(term, course));
        var repository = new CatalogRepository(runtime);
        assertEquals("PREPARING", repository.findTerm(term).orElseThrow().preparationStatus());
        assertEquals(3, repository.findCourse(course).orElseThrow().defaultCredits());
        assertEquals(HASH, repository.findSection(section).orElseThrow().snapshotHash());
        assertEquals(slot, repository.findSlots(section).getFirst().id());
    }

    @Test
    void preparationJobStatusIsClosed() {
        var term = term();
        prepareTerm(term);
        for (String status : List.of("PENDING", "PROCESSING", "RETRYING", "SUCCESS", "FAILED")) {
            // Each state is tested on a separate job; this check does not exercise the worker transitions.
            var id = term();
            prepareTerm(id);
            insertJob(id, status);
            assertEquals(status, new CatalogRepository(runtime).findJobForTerm(id).orElseThrow().status());
        }
        assertState("23514", () -> insertJob(term, "UNRECOGNIZED"));
    }

    @Test
    void runtimeDeletesOnlyExpiredIdempotencyRows() {
        var past = OffsetDateTime.now().minusDays(1);
        var future = past.plusDays(2);
        var expired = idempotency(past.minusDays(1), past);
        var live = idempotency(past, future);
        var permanent = idempotency(past, null);
        assertEquals(0, runtime.update("DELETE FROM idempotency_requests WHERE request_id = ?", live));
        assertEquals(0, runtime.update("DELETE FROM idempotency_requests WHERE request_id = ?", permanent));
        assertEquals(1, runtime.update("DELETE FROM idempotency_requests WHERE request_id = ?", expired));
    }

    private UUID term() {
        return term(UUID.randomUUID().toString(), OPEN, CLOSE, DUE);
    }

    private UUID term(String code, OffsetDateTime open, OffsetDateTime close, OffsetDateTime due) {
        var id = UUID.randomUUID();
        assertEquals(1, runtime.update("""
                INSERT INTO terms (term_id, code, name, registration_open_at, registration_close_at,
                                   payment_due_at, preparation_status, version)
                VALUES (?, ?, 'Fixture term', ?, ?, ?, 'DRAFT', 1)
                """, id, code, open, close, due));
        return id;
    }

    private UUID course(String code) {
        return runtime.queryForObject("""
                INSERT INTO courses (course_id, code, name, default_credits, version)
                VALUES (?, ?, 'Fixture course', 3, 1) RETURNING course_id
                """, UUID.class, UUID.randomUUID(), code);
    }

    private UUID section(UUID term, UUID course) {
        return runtime.queryForObject("""
                INSERT INTO sections (section_id, term_id, course_id, code, course_code_snapshot,
                                      course_name_snapshot, credits, capacity, publication_status, version)
                VALUES (?, ?, ?, 'SEC', 'COURSE', 'Fixture course', 3, 1, 'DRAFT', 1)
                RETURNING section_id
                """, UUID.class, UUID.randomUUID(), term, course);
    }

    private UUID slot(UUID section, int day, String start, String end) {
        return runtime.queryForObject("""
                INSERT INTO section_schedule_slots (slot_id, section_id, day_of_week, start_time, end_time)
                VALUES (?, ?, ?, CAST(? AS time), CAST(? AS time)) RETURNING slot_id
                """, UUID.class, UUID.randomUUID(), section, day, start, end);
    }

    private void prepareTerm(UUID term) {
        runtime.update("""
                UPDATE terms SET preparation_status = 'PREPARING', manifest_version = 1,
                                 manifest_hash = ?, manifest_payload = '{}'::jsonb WHERE term_id = ?
                """, HASH, term);
    }

    private void insertJob(UUID term, String status) {
        var lease = "PROCESSING".equals(status) ? OPEN : null;
        var token = lease == null ? null : UUID.randomUUID();
        runtime.update("""
                INSERT INTO preparation_jobs (job_id, term_id, status, manifest_hash, next_attempt_at, lease_until,
                                              claim_token)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), term, status, HASH, OPEN, lease, token);
    }

    private UUID idempotency(OffsetDateTime created, OffsetDateTime expires) {
        var id = UUID.randomUUID();
        assertNotNull(runtime.queryForObject("""
                INSERT INTO idempotency_requests (request_id, principal_issuer, principal_subject, http_method,
                    resource_path, idempotency_key, request_hash, resource_id, response_status, created_at, expires_at)
                VALUES (?, 'issuer', 'subject', 'DELETE', '/fixture', ?, ?, ?, 204, ?, ?) RETURNING request_id
                """, UUID.class, id, id.toString(), HASH, UUID.randomUUID(), created, expires));
        return id;
    }

    private static void assertState(String expected, Runnable action) {
        var failure = assertThrows(DataAccessException.class, action::run);
        assertEquals(expected, ((SQLException) failure.getMostSpecificCause()).getSQLState());
    }
}
