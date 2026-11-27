package vn.sdu.student.adapters.persistence;

import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.RowMapper;
import vn.sdu.student.domain.Student;
import vn.sdu.student.domain.Student.Status;

public final class StudentRepository {
    private static final String SELECT_STUDENT = """
            SELECT student_id, keycloak_issuer, keycloak_sub, code, full_name, email, status, version
            FROM students
            """;
    private static final RowMapper<Student> STUDENT = (row, index) -> new Student(
            row.getObject("student_id", UUID.class), row.getString("keycloak_issuer"),
            row.getString("keycloak_sub"), row.getString("code"), row.getString("full_name"),
            row.getString("email"), Student.Status.valueOf(row.getString("status")), row.getLong("version"));

    private final JdbcOperations jdbc;

    public StudentRepository(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Student> findById(UUID studentId) {
        return DataAccessUtils.optionalResult(jdbc.query(
                SELECT_STUDENT + "WHERE student_id = ?", STUDENT, studentId));
    }

    public Optional<Student> findByIdentity(String issuer, String subject) {
        if (subject.indexOf(0) >= 0) {
            // PostgreSQL text cannot contain NUL, so this valid ASCII value has no mapping.
            return Optional.empty();
        }
        return DataAccessUtils.optionalResult(jdbc.query(
                SELECT_STUDENT + "WHERE keycloak_issuer = ? AND keycloak_sub = ?", STUDENT, issuer, subject));
    }

    public Optional<Eligibility> eligibility(UUID id) {
        return DataAccessUtils.optionalResult(jdbc.query("""
                SELECT student_id, status, version, clock_timestamp() AS checked_at
                FROM students WHERE student_id = ?
                """, (row, index) -> new Eligibility(row.getObject("student_id", UUID.class),
                Status.valueOf(row.getString("status")), row.getLong("version"),
                row.getObject("checked_at", OffsetDateTime.class)), id));
    }

    public Cohort activeCohort() {
        return jdbc.queryForObject("""
                SELECT statement_timestamp() AS as_of,
                       ARRAY(SELECT student_id FROM students WHERE status = 'ACTIVE' ORDER BY student_id) AS ids
                """, (row, index) -> {
                    var ids = row.getArray("ids");
                    try {
                        return new Cohort(row.getObject("as_of", OffsetDateTime.class),
                                Arrays.stream((UUID[]) ids.getArray()).toList());
                    } finally {
                        ids.free();
                    }
                });
    }

    public record Eligibility(UUID id, Status status, long version, OffsetDateTime checkedAt) {}

    public record Cohort(OffsetDateTime asOf, List<UUID> studentIds) {}

    public Optional<Student> lockById(UUID studentId) {
        return DataAccessUtils.optionalResult(jdbc.query(
                SELECT_STUDENT + "WHERE student_id = ? FOR UPDATE", STUDENT, studentId));
    }

    public boolean insertIfAbsent(Student student, OffsetDateTime at) {
        return jdbc.update("""
                INSERT INTO students (student_id, keycloak_issuer, keycloak_sub, code, full_name, email,
                                      status, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, student.id(), student.issuer(), student.subject(), student.code(), student.fullName(),
                student.email(), student.status().name(), student.version(), at, at) == 1;
    }

    public OffsetDateTime clockTime() {
        return jdbc.queryForObject("SELECT clock_timestamp()", (row, index) -> row.getObject(1, OffsetDateTime.class));
    }

    public void updateStatus(UUID id, Student.Status status, long version, OffsetDateTime at) {
        jdbc.update("UPDATE students SET status = ?, version = ?, updated_at = ? WHERE student_id = ?",
                status.name(), version, at, id);
    }

    public void addHistory(UUID id, Student.Status previous, Student.Status current, long version,
                           OffsetDateTime at, String actorSubject) {
        jdbc.update("""
                INSERT INTO student_status_history (history_id, student_id, previous_status, new_status,
                                                    status_version, changed_at, changed_by)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), id, previous == null ? null : previous.name(),
                current.name(), version, at, actorSubject);
    }

    public void addStatusEvent(UUID eventId, UUID studentId, long version, UUID correlationId,
                               OffsetDateTime at, String body, String hash) {
        jdbc.update("""
                INSERT INTO outbox_events (event_id, event_type, aggregate_type, aggregate_id, aggregate_version,
                                           routing_key, correlation_id, payload, payload_hash, occurred_at,
                                           status, next_attempt_at)
                VALUES (?, 'StudentStatusChanged.v1', 'Student', ?, ?, 'university.student.status-changed.v1',
                        ?, CAST(? AS jsonb), ?, ?, 'PENDING', ?)
                """, eventId, studentId, version, correlationId, body, hash, at, at);
    }

    public void addAudit(String issuer, String subject, String action, UUID studentId,
                         UUID correlationId, String outcome, String reason) {
        jdbc.update("""
                INSERT INTO audit_records (audit_id, actor_issuer, actor_subject, action, resource_id,
                                           correlation_id, outcome, reason)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), issuer, subject, action, studentId, correlationId, outcome, reason);
    }
}
