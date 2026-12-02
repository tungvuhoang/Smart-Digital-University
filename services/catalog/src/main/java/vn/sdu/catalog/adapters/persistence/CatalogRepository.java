package vn.sdu.catalog.adapters.persistence;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.RowMapper;
import vn.sdu.catalog.domain.CatalogRecords.Course;
import vn.sdu.catalog.domain.CatalogRecords.PreparationJob;
import vn.sdu.catalog.domain.CatalogRecords.Section;
import vn.sdu.catalog.domain.CatalogRecords.Slot;
import vn.sdu.catalog.domain.CatalogRecords.Term;

public final class CatalogRepository {
    private static final String SELECT_TERM = """
            SELECT term_id, code, name, registration_open_at, registration_close_at, payment_due_at,
                   preparation_status, registration_status, registration_version, manifest_version,
                   manifest_hash, manifest_payload, fee_policy_id, closure_id, version
            FROM terms WHERE term_id = ?
            """;
    private static final String SELECT_COURSE = """
            SELECT course_id, code, name, default_credits, version FROM courses WHERE course_id = ?
            """;
    private static final RowMapper<Term> TERM = (row, index) -> new Term(row.getObject("term_id", UUID.class),
            row.getString("code"), row.getString("name"), row.getObject("registration_open_at", OffsetDateTime.class),
            row.getObject("registration_close_at", OffsetDateTime.class), row.getObject("payment_due_at", OffsetDateTime.class),
            row.getString("preparation_status"), row.getString("registration_status"), row.getLong("registration_version"),
            row.getLong("manifest_version"), row.getString("manifest_hash"), row.getString("manifest_payload"),
            row.getObject("fee_policy_id", UUID.class), row.getObject("closure_id", UUID.class), row.getLong("version"));
    private static final RowMapper<Course> COURSE = (row, index) -> new Course(row.getObject("course_id", UUID.class),
            row.getString("code"), row.getString("name"), row.getInt("default_credits"), row.getLong("version"));

    private final JdbcOperations jdbc;

    public CatalogRepository(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Term> findTerm(UUID id) {
        return DataAccessUtils.optionalResult(jdbc.query(SELECT_TERM, TERM, id));
    }

    public Optional<Course> findCourse(UUID id) {
        return DataAccessUtils.optionalResult(jdbc.query(SELECT_COURSE, COURSE, id));
    }

    public Optional<Term> lockTerm(UUID id) {
        return DataAccessUtils.optionalResult(jdbc.query(SELECT_TERM + "FOR UPDATE", TERM, id));
    }

    public Optional<Course> lockCourse(UUID id) {
        return DataAccessUtils.optionalResult(jdbc.query(SELECT_COURSE + "FOR UPDATE", COURSE, id));
    }

    public Optional<Term> insertTerm(UUID id, String code, String name, OffsetDateTime openAt,
                                     OffsetDateTime closeAt, OffsetDateTime paymentDueAt) {
        return DataAccessUtils.optionalResult(jdbc.query("""
                INSERT INTO terms (term_id, code, name, registration_open_at, registration_close_at, payment_due_at,
                                   preparation_status, version)
                VALUES (?, ?, ?, ?, ?, ?, 'DRAFT', 1)
                ON CONFLICT (code) DO NOTHING RETURNING *
                """, TERM, id, code, name, openAt, closeAt, paymentDueAt));
    }

    public Term updateTerm(UUID id, String name, OffsetDateTime openAt, OffsetDateTime closeAt,
                           OffsetDateTime paymentDueAt, long version) {
        return jdbc.queryForObject("""
                UPDATE terms SET name = ?, registration_open_at = ?, registration_close_at = ?, payment_due_at = ?,
                                 version = ?, updated_at = clock_timestamp()
                WHERE term_id = ? RETURNING *
                """, TERM, name, openAt, closeAt, paymentDueAt, version, id);
    }

    public Optional<Course> insertCourse(UUID id, String code, String name, int defaultCredits) {
        return DataAccessUtils.optionalResult(jdbc.query("""
                INSERT INTO courses (course_id, code, name, default_credits, version)
                VALUES (?, ?, ?, ?, 1)
                ON CONFLICT (code) DO NOTHING RETURNING *
                """, COURSE, id, code, name, defaultCredits));
    }

    public Course updateCourse(UUID id, String code, String name, int defaultCredits, long version) {
        return jdbc.queryForObject("""
                UPDATE courses SET code = ?, name = ?, default_credits = ?, version = ?, updated_at = clock_timestamp()
                WHERE course_id = ? RETURNING *
                """, COURSE, code, name, defaultCredits, version, id);
    }

    public boolean hasPublishedSection(UUID courseId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM sections WHERE course_id = ? AND publication_status = 'PUBLISHED')
                """, Boolean.class, courseId));
    }

    public void addAudit(String issuer, String subject, String action, UUID resourceId,
                         UUID correlationId, String outcome, String reason) {
        jdbc.update("""
                INSERT INTO audit_records (audit_id, actor_issuer, actor_subject, action, resource_id,
                                           correlation_id, outcome, reason)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), issuer, subject, action, resourceId, correlationId, outcome, reason);
    }

    public Optional<Section> findSection(UUID id) {
        return loadSection(id, "");
    }

    public Optional<Section> lockSection(UUID id) {
        return loadSection(id, "FOR UPDATE");
    }

    private Optional<Section> loadSection(UUID id, String lock) {
        return DataAccessUtils.optionalResult(jdbc.query("""
                SELECT section_id, term_id, course_id, code, course_code_snapshot, course_name_snapshot, credits,
                       capacity, publication_status, snapshot_hash, published_at, version
                FROM sections WHERE section_id = ?
                """ + lock, SECTION, id));
    }

    private static final RowMapper<Section> SECTION = (row, index) -> new Section(row.getObject("section_id", UUID.class),
                row.getObject("term_id", UUID.class), row.getObject("course_id", UUID.class),
                row.getString("code"), row.getString("course_code_snapshot"), row.getString("course_name_snapshot"),
                row.getInt("credits"), row.getInt("capacity"), row.getString("publication_status"),
                row.getString("snapshot_hash"), row.getObject("published_at", OffsetDateTime.class),
                row.getLong("version"));

    public Optional<Section> insertSection(UUID id, UUID termId, Course course, String code, int credits, int capacity) {
        return DataAccessUtils.optionalResult(jdbc.query("""
                INSERT INTO sections (section_id, term_id, course_id, code, course_code_snapshot, course_name_snapshot,
                                      credits, capacity, publication_status, version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'DRAFT', 1)
                ON CONFLICT (term_id, code) DO NOTHING RETURNING *
                """, SECTION, id, termId, course.id(), code, course.code(), course.name(), credits, capacity));
    }

    public Section updateDraftSection(Section section) {
        return jdbc.queryForObject("""
                UPDATE sections SET course_id = ?, code = ?, course_code_snapshot = ?, course_name_snapshot = ?,
                                    credits = ?, capacity = ?, version = ?, updated_at = clock_timestamp()
                WHERE section_id = ? RETURNING *
                """, SECTION, section.courseId(), section.code(), section.courseCodeSnapshot(), section.courseNameSnapshot(),
                section.credits(), section.capacity(), section.version(), section.id());
    }

    public OffsetDateTime clockTime() {
        return jdbc.queryForObject("SELECT clock_timestamp()", (row, index) -> row.getObject(1, OffsetDateTime.class));
    }

    public Section publishSection(UUID id, Course course, long version, String hash, OffsetDateTime at) {
        return jdbc.queryForObject("""
                UPDATE sections SET course_code_snapshot = ?, course_name_snapshot = ?, publication_status = 'PUBLISHED',
                                    snapshot_hash = ?, published_at = ?, updated_at = ?, version = ?
                WHERE section_id = ? RETURNING *
                """, SECTION, course.code(), course.name(), hash, at, at, version, id);
    }

    public void addSectionPublished(UUID eventId, Section section, UUID correlationId, String body, String hash) {
        jdbc.update("""
                INSERT INTO outbox_events (event_id, event_type, aggregate_type, aggregate_id, aggregate_version,
                                           routing_key, correlation_id, payload, payload_hash, occurred_at,
                                           status, next_attempt_at)
                VALUES (?, 'SectionPublished.v1', 'Section', ?, ?, 'university.catalog.section-published.v1',
                        ?, CAST(? AS jsonb), ?, ?, 'PENDING', ?)
                """, eventId, section.id(), section.version(), correlationId, body, hash,
                section.publishedAt(), section.publishedAt());
    }

    public void replaceSlots(UUID sectionId, List<Slot> slots) {
        jdbc.update("DELETE FROM section_schedule_slots WHERE section_id = ?", sectionId);
        jdbc.batchUpdate("""
                INSERT INTO section_schedule_slots (slot_id, section_id, day_of_week, start_time, end_time)
                VALUES (?, ?, ?, ?, ?)
                """, slots, slots.size(), (statement, slot) -> {
            statement.setObject(1, slot.id());
            statement.setObject(2, sectionId);
            statement.setInt(3, slot.dayOfWeek());
            statement.setObject(4, slot.startTime());
            statement.setObject(5, slot.endTime());
        });
    }

    public List<Slot> findSlots(UUID sectionId) {
        return jdbc.query("""
                SELECT slot_id, day_of_week, start_time, end_time FROM section_schedule_slots
                WHERE section_id = ? ORDER BY day_of_week, start_time, end_time
                """, (row, index) -> new Slot(row.getObject("slot_id", UUID.class), row.getInt("day_of_week"),
                row.getObject("start_time", LocalTime.class), row.getObject("end_time", LocalTime.class)), sectionId);
    }

    public Optional<PreparationJob> findJobForTerm(UUID termId) {
        return DataAccessUtils.optionalResult(jdbc.query("""
                SELECT job_id, term_id, status, manifest_hash, attempts, next_attempt_at,
                       lease_until, claim_token, last_error_code, updated_at
                FROM preparation_jobs WHERE term_id = ?
                """, (row, index) -> new PreparationJob(row.getObject("job_id", UUID.class),
                row.getObject("term_id", UUID.class), row.getString("status"), row.getString("manifest_hash"),
                row.getInt("attempts"), row.getObject("next_attempt_at", OffsetDateTime.class),
                row.getObject("lease_until", OffsetDateTime.class), row.getObject("claim_token", UUID.class),
                row.getString("last_error_code"), row.getObject("updated_at", OffsetDateTime.class)), termId));
    }
}
