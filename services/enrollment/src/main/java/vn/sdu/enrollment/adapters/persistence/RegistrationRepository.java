package vn.sdu.enrollment.adapters.persistence;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import vn.sdu.enrollment.application.RegistrationIdempotency.Identity;
import vn.sdu.enrollment.application.RegistrationValidation.Evidence;
import vn.sdu.enrollment.application.RegistrationValidation.Slot;
import vn.sdu.enrollment.application.RegistrationValidation.TermState;

@Repository
public class RegistrationRepository {
    private static final RowMapper<Slot> SLOT = (row, index) -> new Slot(row.getInt(1),
            row.getObject(2, LocalTime.class), row.getObject(3, LocalTime.class));
    private static final String MUTATION_BLOCKED = """
            EXISTS (
                SELECT FROM integrity_blocks WHERE term_id=? AND resolved_at IS NULL AND
                    (scope='TERM' OR (scope='SECTION' AND resource_id=?) OR (scope='STUDENT_TERM' AND resource_id=?))
            )
            """;
    private final JdbcOperations jdbc;

    public RegistrationRepository(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    public Section section(UUID section) {
        return jdbc.query("""
                SELECT term_id, course_id, course_code, credits, capacity FROM catalog_projection WHERE section_id=?
                """, (row, index) -> new Section(section, row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                row.getString(3), row.getInt(4), row.getInt(5)), section).stream().findFirst().orElse(null);
    }

    public UUID expectedTerm(UUID section, UUID projectedTerm) {
        return jdbc.queryForList("""
                SELECT term_id FROM term_manifest_sections WHERE section_id=?
                ORDER BY (term_id=CAST(? AS uuid)) DESC NULLS LAST, term_id LIMIT 1
                """, UUID.class, section, projectedTerm).stream().findFirst().orElse(projectedTerm);
    }

    public Term lockTerm(UUID termId) {
        return jdbc.query("""
                SELECT lifecycle_status, registration_open_at, registration_close_at
                FROM enrollment_terms WHERE term_id=? FOR SHARE
                """, (row, index) -> {
            var close = row.getObject(3, OffsetDateTime.class);
            return new Term(new TermState(row.getString(1), row.getObject(2, OffsetDateTime.class).toInstant(),
                    close.toInstant()), close);
        }, termId).stream().findFirst().orElse(null);
    }

    public int lockCredits(UUID student, UUID term) {
        jdbc.update("""
                INSERT INTO student_term_state(student_id,term_id) VALUES (?,?)
                ON CONFLICT (student_id,term_id) DO NOTHING
                """, student, term);
        return jdbc.queryForObject("""
                SELECT credits FROM student_term_state WHERE student_id=? AND term_id=? FOR UPDATE
                """, Integer.class, student, term);
    }

    public Integer lockSeats(UUID section) {
        return jdbc.queryForList("SELECT used_seats FROM seat_ledger WHERE section_id=? FOR UPDATE",
                Integer.class, section).stream().findFirst().orElse(null);
    }

    public boolean hasSeatLedger(UUID section) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT FROM seat_ledger WHERE section_id=?)",
                Boolean.class, section));
    }

    public Pair lockPair(UUID student, UUID section) {
        return jdbc.query("""
                SELECT pair_version,latest_registration_id FROM enrollment_pair_state
                WHERE student_id=? AND section_id=? FOR UPDATE
                """, (row, index) -> new Pair(row.getLong(1), row.getObject(2, UUID.class)), student, section)
                .stream().findFirst().orElse(null);
    }

    public boolean lockRegistration(UUID registration) {
        return !jdbc.queryForList("SELECT registration_id FROM registrations WHERE registration_id=? FOR UPDATE",
                UUID.class, registration).isEmpty();
    }

    public CancellationTarget cancellationTarget(UUID registration, UUID student) {
        return jdbc.query("""
                SELECT term_id,section_id FROM registrations WHERE registration_id=? AND student_id=?
                """, (row, index) -> new CancellationTarget(row.getObject(1, UUID.class), row.getObject(2, UUID.class)),
                registration, student).stream().findFirst().orElse(null);
    }

    public CancellableRegistration lockForCancellation(UUID registration, UUID student) {
        return jdbc.query("""
                SELECT course_id,course_code,credits,status,enrollment_pair_version,registered_at
                FROM registrations WHERE registration_id=? AND student_id=? FOR UPDATE
                """, (row, index) -> new CancellableRegistration(row.getObject(1, UUID.class), row.getString(2),
                row.getInt(3), row.getString(4), row.getLong(5), row.getObject(6, OffsetDateTime.class)),
                registration, student).stream().findFirst().orElse(null);
    }

    public boolean cancellationBlocked(UUID student, CancellationTarget target) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT " + MUTATION_BLOCKED, Boolean.class,
                target.term(), target.section(), student));
    }

    public Facts facts(UUID student, Section section) {
        return jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT FROM term_manifest_sections m JOIN catalog_projection p
                    ON p.term_id=m.term_id AND p.section_id=m.section_id AND p.snapshot_hash=m.expected_snapshot_hash
                        AND p.snapshot_version=m.expected_version WHERE m.term_id=? AND m.section_id=?
                ), %s, EXISTS (
                    SELECT FROM registrations WHERE student_id=? AND section_id=? AND status='ACTIVE'
                ), EXISTS (
                    SELECT FROM registrations WHERE student_id=? AND term_id=? AND course_id=? AND status='ACTIVE'
                )
                """.formatted(MUTATION_BLOCKED),
                (row, index) -> new Facts(row.getBoolean(1), row.getBoolean(2), row.getBoolean(3), row.getBoolean(4)),
                section.term(), section.id(), section.term(), section.id(), student,
                student, section.id(), student, section.term(), section.course());
    }

    public List<Slot> slots(UUID section) {
        return jdbc.query("SELECT day_of_week,start_time,end_time FROM catalog_schedule_projection WHERE section_id=?",
                SLOT, section);
    }

    public List<Slot> activeSlots(UUID student, UUID term) {
        return jdbc.query("""
                SELECT s.day_of_week,s.start_time,s.end_time
                FROM registrations r JOIN catalog_schedule_projection s ON s.section_id=r.section_id
                WHERE r.student_id=? AND r.term_id=? AND r.status='ACTIVE'
                """, SLOT, student, term);
    }

    public void advancePair(UUID student, UUID section, Pair current, UUID registration, long version, OffsetDateTime at) {
        if (current == null) {
            writeOne(jdbc.update("""
                    INSERT INTO enrollment_pair_state(student_id, section_id, pair_version, desired_status,
                        latest_registration_id, updated_at) VALUES (?,?,?,'UNENROLLED',?,?)
                    """, student, section, version, registration, at));
        } else {
            writeOne(jdbc.update("""
                    UPDATE enrollment_pair_state SET pair_version=?, latest_registration_id=?,updated_at=?
                    WHERE student_id=? AND section_id=?
                    """, version, registration, at, student, section));
        }
    }

    public void insertRegistration(UUID registration, Section section, Evidence eligibility, long version, OffsetDateTime at) {
        writeOne(jdbc.update("""
                INSERT INTO registrations(registration_id,student_id,term_id,section_id,course_id,course_code,credits,
                    status,version,enrollment_pair_version,student_status_version,eligibility_checked_at,registered_at)
                VALUES (?,?,?,?,?,?,?,'ACTIVE',1,?,?,?,?)
                """, registration, eligibility.studentId(), section.term(), section.id(), section.course(),
                section.courseCode(), section.credits(), version, eligibility.statusVersion(),
                eligibility.checkedAt().atOffset(java.time.ZoneOffset.UTC), at));
    }

    public void incrementSeat(UUID section, OffsetDateTime at) {
        changeSeats(section, 1, at);
    }

    public void incrementCredits(UUID student, UUID term, int credits, OffsetDateTime at) {
        changeCredits(student, term, credits, at);
    }

    public void changeSeats(UUID section, int delta, OffsetDateTime at) {
        writeOne(jdbc.update("UPDATE seat_ledger SET used_seats=used_seats+?,updated_at=? WHERE section_id=?",
                delta, at, section));
    }

    public void changeCredits(UUID student, UUID term, int delta, OffsetDateTime at) {
        writeOne(jdbc.update("""
                UPDATE student_term_state SET credits=credits+?,updated_at=? WHERE student_id=? AND term_id=?
                """, delta, at, student, term));
    }

    public void cancel(UUID registration, long pairVersion, OffsetDateTime at) {
        writeOne(jdbc.update("""
                UPDATE registrations SET status='CANCELLED',version=version+1,cancelled_at=?,
                    enrollment_pair_version=?,updated_at=? WHERE registration_id=? AND status='ACTIVE'
                """, at, pairVersion, at, registration));
    }

    public void markUnenrolled(UUID student, UUID section, long version, OffsetDateTime at) {
        writeOne(jdbc.update("""
                UPDATE enrollment_pair_state SET pair_version=?,desired_status='UNENROLLED',updated_at=?
                WHERE student_id=? AND section_id=?
                """, version, at, student, section));
    }

    public void markEnrolled(UUID student, UUID section, OffsetDateTime at) {
        writeOne(jdbc.update("""
                UPDATE enrollment_pair_state SET desired_status='ENROLLED',updated_at=? WHERE student_id=? AND section_id=?
                """, at, student, section));
    }

    public void audit(Identity actor, UUID resource, UUID correlation, String outcome, String code) {
        audit(actor.issuer(), actor.subject(), "REGISTRATION_CREATE", resource, correlation, outcome, code);
    }

    public void audit(String issuer, String subject, String action, UUID resource, UUID correlation, String outcome, String code) {
        writeOne(jdbc.update("""
                INSERT INTO audit_records(audit_id,actor_issuer,actor_subject,action,resource_id,correlation_id,outcome,reason)
                VALUES (?,?,?,?,?,?,?,?)
                """, UUID.randomUUID(), issuer, subject, action, resource, correlation, outcome, code));
    }

    private static void writeOne(int affected) {
        if (affected != 1) throw new IllegalStateException("Registration write affected an unexpected row count");
    }

    public record Section(UUID id, UUID term, UUID course, String courseCode, int credits, int capacity) {}

    public record Term(TermState state, OffsetDateTime closeAt) {}

    public record Pair(long version, UUID latest) {}

    public record CancellationTarget(UUID term, UUID section) {}

    public record CancellableRegistration(UUID course, String courseCode, int credits, String status, long pairVersion,
                                          OffsetDateTime registeredAt) {}

    public record Facts(boolean manifestMatch, boolean integrityBlocked, boolean duplicateSection, boolean duplicateCourse) {}
}
