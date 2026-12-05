package vn.sdu.billing.adapters.persistence;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.billing.adapters.persistence.DraftRepository.Line;
import vn.sdu.billing.domain.FinalSnapshotPage.Row;

public final class SnapshotRepository {
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(JsonWriteFeature.ESCAPE_NON_ASCII, JsonWriteFeature.ESCAPE_FORWARD_SLASHES,
                    JsonWriteFeature.WRITE_HEX_UPPER_CASE).build();
    private final JdbcTemplate jdbc;

    public SnapshotRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public UUID lastRegistration(UUID closure) {
        return jdbc.queryForList("""
                SELECT registration_id FROM final_registration_snapshot
                WHERE closure_id=? ORDER BY registration_id DESC LIMIT 1
                """, UUID.class, closure).stream().findFirst().orElse(null);
    }

    public Row row(UUID closure, UUID registration) {
        return jdbc.query("""
                SELECT registration_id,student_id,term_id,section_id,course_id,course_code,credits
                FROM final_registration_snapshot WHERE closure_id=? AND registration_id=?
                """, (rows, index) -> map(rows), closure, registration).stream().findFirst().orElse(null);
    }

    public List<Line> invoiceLines(UUID closure, UUID student) {
        return jdbc.query("""
                SELECT registration_id,section_id,course_id,course_code,credits
                FROM final_registration_snapshot WHERE closure_id=? AND student_id=? ORDER BY registration_id
                """, (row, index) -> DraftRepository.mapLine(row), closure, student);
    }

    public void insert(UUID closure, Row row) {
        jdbc.update("""
                INSERT INTO final_registration_snapshot(closure_id,registration_id,student_id,term_id,
                    section_id,course_id,course_code,credits) VALUES (?,?,?,?,?,?,?,?)
                """, closure, row.registrationId(), row.studentId(), row.termId(), row.sectionId(),
                row.courseId(), row.courseCode(), row.credits());
    }

    public boolean violatesInvariants(UUID closure, long unitPrice) {
        var unsafe = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT student_id FROM final_registration_snapshot WHERE closure_id=? GROUP BY student_id
                    HAVING SUM(credits)>24 OR SUM(credits)::numeric*?>9007199254740991
                        OR COUNT(*)<>COUNT(DISTINCT section_id) OR COUNT(*)<>COUNT(DISTINCT course_id)
                ) OR EXISTS (
                    SELECT section_id FROM final_registration_snapshot WHERE closure_id=? GROUP BY section_id
                    HAVING COUNT(DISTINCT (course_id,course_code,credits))<>1
                )
                """, Boolean.class, closure, unitPrice, closure);
        return Boolean.TRUE.equals(unsafe);
    }

    public Digest digest(UUID closure) {
        ResultSetExtractor<Digest> digestRows = SnapshotRepository::digest;
        return jdbc.query(connection -> {
            var query = connection.prepareStatement("""
                    SELECT registration_id,student_id,term_id,section_id,course_id,course_code,credits
                    FROM final_registration_snapshot WHERE closure_id=? ORDER BY registration_id
                    """);
            query.setObject(1, closure);
            query.setFetchSize(256);
            return query;
        }, digestRows);
    }

    private static Digest digest(ResultSet rows) throws SQLException {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            int count = 0;
            digest.update((byte) '[');
            while (rows.next()) {
                if (count > 0) digest.update((byte) ',');
                var row = map(rows);
                // Fixed RFC 8785 field order. Credits are the only numeric field.
                var json = JSON.createObjectNode().put("courseCode", row.courseCode())
                        .put("courseId", row.courseId().toString()).put("credits", row.credits())
                        .put("registrationId", row.registrationId().toString()).put("sectionId", row.sectionId().toString())
                        .put("studentId", row.studentId().toString()).put("termId", row.termId().toString());
                digest.update(JSON.writeValueAsString(json).getBytes(StandardCharsets.UTF_8));
                count = Math.incrementExact(count);
            }
            digest.update((byte) ']');
            return new Digest(count, HexFormat.of().formatHex(digest.digest()));
        } catch (NoSuchAlgorithmException missingSha256) {
            throw new IllegalStateException("SHA-256 unavailable", missingSha256);
        }
    }

    private static Row map(ResultSet row) throws SQLException {
        return new Row(row.getObject(1, UUID.class), row.getObject(2, UUID.class), row.getObject(3, UUID.class),
                row.getObject(4, UUID.class), row.getObject(5, UUID.class), row.getString(6), row.getInt(7));
    }

    public record Digest(int count, String hash) {}
}
