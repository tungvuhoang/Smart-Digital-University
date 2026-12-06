package vn.sdu.enrollment.adapters.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Repository;

@Repository
public class EnrollmentReadRepository {
    private final JdbcOperations jdbc;

    public EnrollmentReadRepository(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Availability> availability(UUID section) {
        return jdbc.query("""
                SELECT l.capacity,l.used_seats,t.lifecycle_status,statement_timestamp() AS as_of,
                    m.section_id IS NOT NULL AS manifested
                FROM catalog_projection p
                LEFT JOIN enrollment_terms t ON t.term_id=p.term_id
                LEFT JOIN term_manifest_sections m ON m.term_id=p.term_id AND m.section_id=p.section_id
                LEFT JOIN seat_ledger l ON l.section_id=p.section_id
                WHERE p.section_id=?
                """, (row, index) -> new Availability(section, row.getObject("capacity", Integer.class),
                row.getInt("used_seats"), row.getString("lifecycle_status"), instant(row, "as_of"),
                row.getBoolean("manifested")), section).stream().findFirst();
    }

    public RegistrationPage list(UUID student, UUID term, String status, long page, int size) {
        // Produce the count and page from the same statement snapshot, even when the offset is past the end.
        return jdbc.query("""
                WITH owned AS (
                    SELECT registration_id,term_id,section_id,course_id,course_code,credits,status,version,
                        enrollment_pair_version,registered_at,cancelled_at
                    FROM registrations
                    WHERE student_id=? AND (?::uuid IS NULL OR term_id=?) AND (?::text IS NULL OR status=?)
                ),
                totals AS (SELECT count(*) AS total FROM owned),
                selected AS (SELECT * FROM owned ORDER BY registration_id LIMIT ? OFFSET ?)
                SELECT totals.total,selected.* FROM totals LEFT JOIN selected ON true
                ORDER BY selected.registration_id
                """, rows -> {
            var items = new ArrayList<Registration>();
            long total = 0;
            while (rows.next()) {
                total = rows.getLong("total");
                var id = uuid(rows, "registration_id");
                if (id != null) {
                    items.add(new Registration(id, uuid(rows, "term_id"), uuid(rows, "section_id"),
                            uuid(rows, "course_id"), rows.getString("course_code"), rows.getInt("credits"),
                            rows.getString("status"), rows.getLong("version"),
                            rows.getLong("enrollment_pair_version"), instant(rows, "registered_at"),
                            instant(rows, "cancelled_at")));
                }
            }
            return new RegistrationPage(List.copyOf(items), page, size, total, Math.ceilDiv(total, size));
        }, student, term, term, status, status, size, Math.multiplyExact(page, size));
    }

    public Optional<Ownership> ownership(UUID registration) {
        return jdbc.query("""
                SELECT student_id,section_id,term_id,status,enrollment_pair_version,
                    CASE WHEN status='CANCELLED' THEN cancelled_at ELSE registered_at END AS updated_at
                FROM registrations
                WHERE registration_id=?
                """, (row, index) -> new Ownership(registration, uuid(row, "student_id"), uuid(row, "section_id"),
                uuid(row, "term_id"), row.getString("status"), row.getLong("enrollment_pair_version"),
                instant(row, "updated_at")),
                registration).stream().findFirst();
    }

    public List<SnapshotRow> snapshotRows(UUID term, UUID after, int limit) {
        String sql = """
                SELECT registration_id,student_id,term_id,section_id,course_id,course_code,credits
                FROM registrations WHERE term_id=? AND status='ACTIVE'
                """;
        Object[] parameters = after == null ? new Object[]{term, limit} : new Object[]{term, after, limit};
        if (after != null) sql += " AND registration_id > ?";
        return jdbc.query(sql + " ORDER BY registration_id LIMIT ?",
                (row, index) -> new SnapshotRow(uuid(row, "registration_id"), uuid(row, "student_id"), term,
                        uuid(row, "section_id"), uuid(row, "course_id"), row.getString("course_code"),
                        row.getInt("credits")), parameters);
    }

    private static UUID uuid(ResultSet row, String name) throws SQLException {
        return row.getObject(name, UUID.class);
    }

    private static String instant(ResultSet row, String name) throws SQLException {
        var value = row.getObject(name, OffsetDateTime.class);
        return value == null ? null : value.toInstant().toString();
    }

    public record Availability(UUID sectionId, Integer capacity, int usedSeats, String registrationStatus,
                               String asOf, boolean manifested) {}

    public record Registration(UUID registrationId, UUID termId, UUID sectionId, UUID courseId, String courseCode,
                               int credits, String status, long version, long enrollmentPairVersion,
                               String registeredAt, String cancelledAt) {}

    public record RegistrationPage(List<Registration> items, long page, int size, long totalElements, long totalPages) {}

    public record Ownership(UUID registrationId, UUID studentId, UUID sectionId, UUID termId, String status,
                            long enrollmentPairVersion, String updatedAt) {}

    public record SnapshotRow(UUID registrationId, UUID studentId, UUID termId, UUID sectionId, UUID courseId,
                              String courseCode, int credits) {}
}
