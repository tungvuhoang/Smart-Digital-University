package vn.sdu.catalog.adapters.persistence;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.RowMapper;
import vn.sdu.catalog.domain.CatalogRecords.Course;
import vn.sdu.catalog.domain.CatalogRecords.ManifestSection;
import vn.sdu.catalog.domain.CatalogRecords.PreparationJob;
import vn.sdu.catalog.domain.CatalogRecords.PreparationOrigin;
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
    private static final RowMapper<PreparationJob> JOB = (row, index) -> new PreparationJob(
            row.getObject("job_id", UUID.class), row.getObject("term_id", UUID.class), row.getString("status"),
            row.getString("manifest_hash"), row.getInt("attempts"), row.getObject("next_attempt_at", OffsetDateTime.class),
            row.getObject("lease_until", OffsetDateTime.class), row.getObject("claim_token", UUID.class),
            row.getString("last_error_code"), row.getObject("updated_at", OffsetDateTime.class));

    private final JdbcOperations jdbc;

    public CatalogRepository(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Term> findTerm(UUID id) {
        return DataAccessUtils.optionalResult(jdbc.query(SELECT_TERM, TERM, id));
    }

    public Page<Term> listTerms(boolean admin, long page, int size) {
        return jdbc.query("""
                WITH visible AS NOT MATERIALIZED (
                    SELECT * FROM terms WHERE ? OR preparation_status='PREPARED'
                ),
                totals AS (SELECT count(*) AS total FROM visible),
                selected AS (SELECT * FROM visible ORDER BY term_id LIMIT ? OFFSET ?)
                SELECT totals.total,selected.* FROM totals LEFT JOIN selected ON true ORDER BY selected.term_id
                """, rows -> {
            var items = new ArrayList<Term>();
            long total = 0;
            while (rows.next()) {
                total = rows.getLong("total");
                if (rows.getObject("term_id") != null) items.add(TERM.mapRow(rows, items.size()));
            }
            return new Page<>(List.copyOf(items), page, size, total, Math.ceilDiv(total, size));
        }, admin, size, Math.multiplyExact(page, size));
    }

    public Page<Course> listCourses(long page, int size) {
        return jdbc.query("""
                WITH totals AS (SELECT count(*) AS total FROM courses),
                selected AS (SELECT * FROM courses ORDER BY course_id LIMIT ? OFFSET ?)
                SELECT totals.total, selected.* FROM totals LEFT JOIN selected ON true ORDER BY selected.course_id
                """, rows -> {
            var items = new ArrayList<Course>();
            long total = 0;
            while (rows.next()) {
                total = rows.getLong("total");
                if (rows.getObject("course_id") != null) items.add(COURSE.mapRow(rows, items.size()));
            }
            return new Page<>(List.copyOf(items), page, size, total, Math.ceilDiv(total, size));
        }, size, Math.multiplyExact(page, size));
    }

    public Page<TermOption> listTermOptions(boolean finance, long page, int size) {
        return jdbc.query("""
                WITH visible AS NOT MATERIALIZED (
                    SELECT term_id,code,name FROM terms WHERE ? OR preparation_status='PREPARED'
                ), totals AS (SELECT count(*) AS total FROM visible),
                selected AS (SELECT * FROM visible ORDER BY term_id LIMIT ? OFFSET ?)
                SELECT totals.total,selected.* FROM totals LEFT JOIN selected ON true ORDER BY selected.term_id
                """, rows -> {
            var items = new ArrayList<TermOption>();
            long total = 0;
            while (rows.next()) {
                total = rows.getLong("total");
                if (rows.getObject("term_id") != null) items.add(new TermOption(
                        rows.getObject("term_id", UUID.class), rows.getString("code"), rows.getString("name")));
            }
            return new Page<>(List.copyOf(items), page, size, total, Math.ceilDiv(total, size));
        }, finance, size, Math.multiplyExact(page, size));
    }

    public record TermOption(UUID termId, String code, String name) {}

    public Optional<Page<SectionListing>> listSections(UUID term, boolean admin, long page, int size) {
        return jdbc.query("""
                WITH visible_term AS (
                    SELECT term_id,registration_status FROM terms WHERE term_id=? AND (? OR preparation_status='PREPARED')
                ),
                visible AS NOT MATERIALIZED (
                    SELECT s.*,t.registration_status FROM sections s JOIN visible_term t USING (term_id)
                    WHERE ? OR s.publication_status='PUBLISHED'
                ),
                totals AS (SELECT count(*) AS total FROM visible),
                selected AS (SELECT * FROM visible ORDER BY section_id LIMIT ? OFFSET ?)
                SELECT totals.total,selected.*, l.slot_id,l.day_of_week,l.start_time,l.end_time
                FROM visible_term CROSS JOIN totals LEFT JOIN selected ON true
                LEFT JOIN section_schedule_slots l ON l.section_id=selected.section_id
                ORDER BY selected.section_id,l.day_of_week,l.start_time,l.end_time
                """, rows -> {
            if (!rows.next()) return Optional.empty();
            long total = rows.getLong("total");
            var entries = new LinkedHashMap<UUID, SectionListing>();
            do {
                UUID sectionId = rows.getObject("section_id", UUID.class);
                if (sectionId == null) break;
                var entry = entries.get(sectionId);
                if (entry == null) {
                    var section = SECTION.mapRow(rows, entries.size());
                    String lifecycle = rows.getString("registration_status");
                    String status = "PUBLISHED".equals(section.publicationStatus())
                            && ("OPEN".equals(lifecycle) || "CLOSED".equals(lifecycle))
                            ? lifecycle : section.publicationStatus();
                    entry = new SectionListing(section, status, new ArrayList<>());
                    entries.put(sectionId, entry);
                }
                if (rows.getObject("slot_id") != null) entry.slots().add(SLOT.mapRow(rows, entry.slots().size()));
            } while (rows.next());
            var items = entries.values().stream().map(item ->
                    new SectionListing(item.section(), item.status(), List.copyOf(item.slots()))).toList();
            return Optional.of(new Page<>(items, page, size, total, Math.ceilDiv(total, size)));
        }, term, admin, admin, size, Math.multiplyExact(page, size));
    }

    public Optional<RegistrationPreparation> registrationPreparation(UUID term) {
        return DataAccessUtils.optionalResult(jdbc.query("""
                SELECT t.preparation_status,t.registration_version,
                    COALESCE(jsonb_array_length(t.manifest_payload->'expectedSections'),0) AS expected_sections,
                    j.last_error_code,GREATEST(t.updated_at,j.updated_at) AS updated_at
                FROM terms t LEFT JOIN preparation_jobs j ON j.term_id=t.term_id WHERE t.term_id=?
                """, (row, index) -> new RegistrationPreparation(row.getString("preparation_status"),
                row.getLong("registration_version"), row.getInt("expected_sections"), row.getString("last_error_code"),
                row.getObject("updated_at", OffsetDateTime.class)), term));
    }

    public record Page<T>(List<T> items, long page, int size, long totalElements, long totalPages) {
        public <R> Page<R> map(Function<T, R> convert) {
            return new Page<>(items.stream().map(convert).toList(), page, size, totalElements, totalPages);
        }
    }

    public record SectionListing(Section section, String status, List<Slot> slots) {}

    public record RegistrationPreparation(String preparationStatus, long registrationVersion, int expectedSections,
                                          String lastErrorCode, OffsetDateTime updatedAt) {}

    public Optional<Course> findCourse(UUID id) {
        return DataAccessUtils.optionalResult(jdbc.query(SELECT_COURSE, COURSE, id));
    }

    public Optional<Term> lockTerm(UUID id) {
        return DataAccessUtils.optionalResult(jdbc.query(SELECT_TERM + "FOR UPDATE", TERM, id));
    }

    public void projectTermLifecycle(UUID id, String status, long version, UUID closureId) {
        int updated = jdbc.update("""
                UPDATE terms SET registration_status=?,registration_version=?,closure_id=?,updated_at=clock_timestamp()
                WHERE term_id=? AND registration_version<?
                """, status, version, closureId, id, version);
        if (updated != 1) throw new IllegalStateException("Locked Catalog term lifecycle could not be projected");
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
        addAudit(issuer, subject, action, resourceId, correlationId, outcome, reason, "{}");
    }

    public void addAudit(String issuer, String subject, String action, UUID resourceId,
                         UUID correlationId, String outcome, String reason, String metadata) {
        jdbc.update("""
                INSERT INTO audit_records (audit_id, actor_issuer, actor_subject, action, resource_id,
                                           correlation_id, outcome, reason, metadata)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                """, UUID.randomUUID(), issuer, subject, action, resourceId, correlationId, outcome, reason, metadata);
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

    private static final RowMapper<Slot> SLOT = (row, index) -> new Slot(row.getObject("slot_id", UUID.class),
            row.getInt("day_of_week"), row.getObject("start_time", LocalTime.class), row.getObject("end_time", LocalTime.class));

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
                """, SLOT, sectionId);
    }

    public List<ManifestSection> findManifestSections(UUID termId) {
        return jdbc.query("""
                SELECT section_id, version, snapshot_hash FROM sections
                WHERE term_id = ? ORDER BY section_id LIMIT 1001
                """, (row, index) -> new ManifestSection(row.getObject("section_id", UUID.class),
                row.getLong("version"), row.getString("snapshot_hash")), termId);
    }

    public void lockManifest(UUID termId, long termVersion, long manifestVersion, String hash, String payload) {
        jdbc.update("""
                UPDATE terms SET preparation_status = 'PREPARING', manifest_version = ?, manifest_hash = ?,
                    manifest_payload = CAST(? AS jsonb), version = ?, updated_at = clock_timestamp()
                WHERE term_id = ?
                """, manifestVersion, hash, payload, termVersion, termId);
    }

    public void insertPreparationJob(UUID jobId, UUID termId, String manifestHash) {
        jdbc.update("""
                INSERT INTO preparation_jobs (job_id, term_id, status, manifest_hash, attempts,
                                              next_attempt_at, updated_at)
                VALUES (?, ?, 'PENDING', ?, 0, clock_timestamp(), clock_timestamp())
                """, jobId, termId, manifestHash);
    }

    public Optional<PreparationJob> findJobForTerm(UUID termId) {
        return DataAccessUtils.optionalResult(jdbc.query("""
                SELECT * FROM preparation_jobs WHERE term_id = ?
                """, JOB, termId));
    }

    public Optional<PreparationOrigin> findPreparationOrigin(UUID termId, UUID jobId) {
        return DataAccessUtils.optionalResult(jdbc.query("""
                SELECT actor_issuer, actor_subject, correlation_id FROM audit_records
                WHERE resource_id = ? AND action = 'TERM_PREPARE' AND outcome = 'SUCCESS'
                    AND metadata->>'jobId' = ?
                """, (row, index) -> new PreparationOrigin(row.getString("actor_issuer"),
                row.getString("actor_subject"), row.getObject("correlation_id", UUID.class)), termId,
                jobId.toString()));
    }

    public boolean retryFailedPreparation(UUID jobId) {
        return jdbc.update("""
                UPDATE preparation_jobs SET status = 'PENDING', next_attempt_at = clock_timestamp(),
                    updated_at = clock_timestamp()
                WHERE job_id = ? AND status = 'FAILED'
                """, jobId) == 1;
    }

    public void setPreparationTransactionLimits() {
        jdbc.execute("SET LOCAL lock_timeout = '1s'");
        jdbc.execute("SET LOCAL statement_timeout = '3s'");
    }

    public Optional<PreparationJob> claimPreparation(UUID token) {
        return DataAccessUtils.optionalResult(jdbc.query("""
                WITH candidate AS (
                    SELECT job_id FROM preparation_jobs
                    WHERE (status IN ('PENDING', 'RETRYING') AND next_attempt_at <= clock_timestamp())
                       OR (status = 'PROCESSING' AND lease_until <= clock_timestamp())
                    ORDER BY next_attempt_at, job_id
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE preparation_jobs j
                SET status = 'PROCESSING', attempts = attempts + 1, claim_token = ?,
                    lease_until = clock_timestamp() + interval '60 seconds', updated_at = clock_timestamp()
                FROM candidate WHERE j.job_id = candidate.job_id RETURNING j.*
                """, JOB, token));
    }

    public Optional<PreparationJob> lockPreparationClaim(UUID jobId, UUID token) {
        return DataAccessUtils.optionalResult(jdbc.query("""
                SELECT * FROM preparation_jobs
                WHERE job_id = ? AND status = 'PROCESSING' AND claim_token = ? FOR UPDATE
                """, JOB, jobId, token));
    }

    public boolean finishPreparationClaim(PreparationJob job, String status, String error, int delaySeconds) {
        return jdbc.update("""
                UPDATE preparation_jobs SET status = ?, last_error_code = ?, claim_token = NULL, lease_until = NULL,
                    next_attempt_at = clock_timestamp() + make_interval(secs => ?), updated_at = clock_timestamp()
                WHERE job_id = ? AND status = 'PROCESSING' AND claim_token = ? AND lease_until > clock_timestamp()
                """, status, error, delaySeconds, job.id(), job.claimToken()) == 1;
    }

    public void markTermPrepared(UUID termId, UUID feePolicyId, long version, OffsetDateTime occurredAt) {
        jdbc.update("""
                UPDATE terms SET preparation_status = 'PREPARED', fee_policy_id = ?, version = ?, updated_at = ?
                WHERE term_id = ?
                """, feePolicyId, version, occurredAt, termId);
    }

    public void addTermPrepared(UUID eventId, UUID termId, long version, UUID correlationId,
                                String body, String hash, OffsetDateTime occurredAt) {
        jdbc.update("""
                INSERT INTO outbox_events (event_id, event_type, aggregate_type, aggregate_id, aggregate_version,
                                           routing_key, correlation_id, payload, payload_hash, occurred_at,
                                           status, next_attempt_at)
                VALUES (?, 'TermRegistrationPrepared.v1', 'CatalogTerm', ?, ?, 'university.catalog.term-prepared.v1',
                        ?, CAST(? AS jsonb), ?, ?, 'PENDING', ?)
                """, eventId, termId, version, correlationId, body, hash, occurredAt, occurredAt);
    }
}
