package vn.sdu.enrollment.adapters.persistence;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Repository;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class TermOpenRepository {
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(JsonWriteFeature.ESCAPE_NON_ASCII, JsonWriteFeature.ESCAPE_FORWARD_SLASHES,
                    JsonWriteFeature.WRITE_HEX_UPPER_CASE).build();
    private final JdbcOperations jdbc;

    public TermOpenRepository(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    public void boundWaits() {
        jdbc.execute("SET LOCAL lock_timeout = '1s'");
        jdbc.execute("SET LOCAL statement_timeout = '3s'");
    }

    public Optional<Term> lock(UUID id) {
        return term(id, " FOR UPDATE");
    }

    public Optional<Term> find(UUID id) {
        return term(id, "");
    }

    public Optional<LifecycleProgress> progress(UUID id) {
        return jdbc.query("""
                SELECT t.*, (
                    SELECT count(*) FROM term_manifest_sections m
                    JOIN catalog_projection p ON p.term_id=m.term_id AND p.section_id=m.section_id
                        AND p.snapshot_version=m.expected_version AND p.snapshot_hash=m.expected_snapshot_hash
                    WHERE m.term_id=t.term_id
                ) AS received_sections,
                CASE WHEN t.lifecycle_status='PREPARING' AND statement_timestamp()>=t.registration_close_at
                    THEN 'TERM_NOT_READY' END AS last_error_code
                FROM enrollment_terms t WHERE t.term_id=?
                """, (row, index) -> new LifecycleProgress(readTerm(id, row), row.getInt("expected_section_count"),
                row.getInt("received_sections"), row.getObject("updated_at", OffsetDateTime.class),
                row.getString("last_error_code")), id).stream().findFirst();
    }

    private Optional<Term> term(UUID id, String lockClause) {
        return jdbc.query("""
                SELECT lifecycle_status,lifecycle_version,registration_open_at,registration_close_at,payment_due_at,
                    fee_policy_id,unit_price_vnd,ready_at,opened_at,closure_id,final_registration_count,final_snapshot_hash,closed_at
                FROM enrollment_terms WHERE term_id=?""" + lockClause,
                (row, index) -> readTerm(id, row), id).stream().findFirst();
    }

    private static Term readTerm(UUID id, ResultSet row) throws SQLException {
        return new Term(id, row.getString("lifecycle_status"), row.getLong("lifecycle_version"),
                row.getObject("registration_open_at", OffsetDateTime.class),
                row.getObject("registration_close_at", OffsetDateTime.class),
                row.getObject("payment_due_at", OffsetDateTime.class), row.getObject("fee_policy_id", UUID.class),
                row.getLong("unit_price_vnd"), row.getObject("ready_at", OffsetDateTime.class),
                row.getObject("opened_at", OffsetDateTime.class), row.getObject("closure_id", UUID.class),
                row.getObject("final_registration_count", Integer.class), row.getString("final_snapshot_hash"),
                row.getObject("closed_at", OffsetDateTime.class));
    }

    public Preconditions preconditions(UUID id) {
        return jdbc.queryForObject("""
                SELECT (%s), (%s) FROM enrollment_terms t WHERE t.term_id=?
                """.formatted(ReadinessConditions.BLOCKED, ReadinessConditions.COMPLETE),
                (row, index) -> new Preconditions(row.getBoolean(1), row.getBoolean(2)), id);
    }

    public OffsetDateTime clock() {
        return jdbc.queryForObject("SELECT clock_timestamp()", (row, index) -> row.getObject(1, OffsetDateTime.class));
    }

    public void open(UUID termId, long version, OffsetDateTime openedAt) {
        int updated = jdbc.update("""
                UPDATE enrollment_terms SET lifecycle_status='OPEN',lifecycle_version=?,opened_at=?,updated_at=?
                WHERE term_id=? AND lifecycle_status='READY'
                """, version, openedAt, openedAt, termId);
        if (updated != 1) throw new IllegalStateException("Locked enrollment term could not be opened");
    }

    public void audit(UUID term, String issuer, String subject, UUID correlation, String outcome, String reason) {
        audit(term, issuer, subject, correlation, "TERM_OPEN", outcome, reason);
    }

    public void audit(UUID resource, String issuer, String subject, UUID correlation, String action, String outcome, String reason) {
        int inserted = jdbc.update("""
                INSERT INTO audit_records (audit_id,actor_issuer,actor_subject,action,resource_id,correlation_id,outcome,reason)
                VALUES (?,?,?,?,?,?,?,?)
                """, UUID.randomUUID(), issuer, subject, action, resource, correlation, outcome, reason);
        if (inserted != 1) throw new IllegalStateException("Enrollment audit was not persisted");
    }

    public boolean blocked(UUID term) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT (%s) FROM enrollment_terms t WHERE t.term_id=?
                """.formatted(ReadinessConditions.BLOCKED), Boolean.class, term));
    }

    public List<UUID> dueForClosing() {
        return jdbc.queryForList("""
                SELECT term_id FROM enrollment_terms t WHERE lifecycle_status IN ('READY','OPEN')
                    AND registration_close_at<=clock_timestamp() AND NOT (%s)
                ORDER BY registration_close_at,term_id
                """.formatted(ReadinessConditions.BLOCKED), UUID.class);
    }

    public Snapshot finalSnapshot(UUID term) {
        return jdbc.query(connection -> {
            var query = connection.prepareStatement("""
                    SELECT registration_id,student_id,term_id,section_id,course_id,course_code,credits
                    FROM registrations WHERE term_id=? AND status='ACTIVE' ORDER BY registration_id
                    """);
            query.setObject(1, term);
            query.setFetchSize(256);
            return query;
        }, TermOpenRepository::digestSnapshot);
    }

    private static Snapshot digestSnapshot(ResultSet rows) throws SQLException {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            int count = 0;
            digest.update((byte) '[');
            while (rows.next()) {
                if (count != 0) digest.update((byte) ',');
                // The snapshot has fixed keys in RFC 8785 order and credits is its only numeric field.
                var row = JSON.createObjectNode()
                        .put("courseCode", rows.getString(6))
                        .put("courseId", rows.getObject(5, UUID.class).toString())
                        .put("credits", rows.getInt(7))
                        .put("registrationId", rows.getObject(1, UUID.class).toString())
                        .put("sectionId", rows.getObject(4, UUID.class).toString())
                        .put("studentId", rows.getObject(2, UUID.class).toString())
                        .put("termId", rows.getObject(3, UUID.class).toString());
                digest.update(JSON.writeValueAsString(row).getBytes(StandardCharsets.UTF_8));
                count = Math.incrementExact(count);
            }
            digest.update((byte) ']');
            return new Snapshot(count, HexFormat.of().formatHex(digest.digest()));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Final registration snapshot could not be hashed", failure);
        }
    }

    public void close(UUID term, long version, UUID closure, Snapshot snapshot, OffsetDateTime at) {
        int updated = jdbc.update("""
                UPDATE enrollment_terms SET lifecycle_status='CLOSED',lifecycle_version=?,closure_id=?,
                    final_registration_count=?,final_snapshot_hash=?,closed_at=?,updated_at=?
                WHERE term_id=? AND lifecycle_status IN ('READY','OPEN')
                """, version, closure, snapshot.registrationCount(), snapshot.hash(), at, at, term);
        if (updated != 1) throw new IllegalStateException("Locked enrollment term could not be closed");
    }

    public record Term(UUID id, String status, long version, OffsetDateTime openAt, OffsetDateTime closeAt,
                       OffsetDateTime dueAt, UUID feePolicyId, long unitPrice, OffsetDateTime readyAt,
                       OffsetDateTime openedAt, UUID closureId, Integer registrationCount, String snapshotHash,
                       OffsetDateTime closedAt) {}

    public record Preconditions(boolean blocked, boolean complete) {}

    public record LifecycleProgress(Term term, int expectedSections, int receivedSections, OffsetDateTime updatedAt,
                                    String lastErrorCode) {}

    public record Snapshot(int registrationCount, String hash) {}
}
