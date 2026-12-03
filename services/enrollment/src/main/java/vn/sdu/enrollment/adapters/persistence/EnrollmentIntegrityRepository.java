package vn.sdu.enrollment.adapters.persistence;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Repository;

@Repository
public class EnrollmentIntegrityRepository {
    private final JdbcOperations jdbc;

    public EnrollmentIntegrityRepository(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    public List<UUID> checkableTerms() {
        return jdbc.queryForList("""
                SELECT term_id FROM enrollment_terms WHERE lifecycle_status IN ('READY','OPEN') ORDER BY term_id
                """, UUID.class);
    }

    public List<Discrepancy> discrepancies(UUID term) {
        return jdbc.query("""
                WITH active AS (
                    SELECT section_id,student_id,credits FROM registrations WHERE term_id=? AND status='ACTIVE'
                ), seats AS (
                    SELECT section_id,count(*) AS expected FROM active GROUP BY section_id
                ), credits AS (
                    SELECT student_id,sum(credits) AS expected FROM active GROUP BY student_id
                )
                SELECT 'SECTION' AS scope,p.section_id AS resource_id,'SEAT_COUNTER_MISMATCH' AS reason,
                    COALESCE(s.expected,0) AS expected,l.used_seats::bigint AS observed
                FROM catalog_projection p
                LEFT JOIN seat_ledger l ON l.section_id=p.section_id
                LEFT JOIN seats s ON s.section_id=p.section_id
                WHERE p.term_id=? AND l.used_seats IS DISTINCT FROM COALESCE(s.expected,0)
                UNION ALL
                SELECT 'STUDENT_TERM',st.student_id,'CREDIT_COUNTER_MISMATCH',
                    COALESCE(c.expected,0),st.credits::bigint
                FROM student_term_state st
                LEFT JOIN credits c ON c.student_id=st.student_id
                WHERE st.term_id=? AND st.credits IS DISTINCT FROM COALESCE(c.expected,0)
                """, (row, index) -> new Discrepancy(row.getString("scope"), row.getObject("resource_id", UUID.class),
                row.getString("reason"), row.getLong("expected"), row.getObject("observed", Long.class)),
                term, term, term);
    }

    public boolean block(UUID term, Discrepancy discrepancy) {
        return jdbc.update("""
                INSERT INTO integrity_blocks (block_id,term_id,scope,resource_id,reason,evidence)
                VALUES (?,?,?,?,?,jsonb_build_object('expected',?::bigint,'observed',?::bigint))
                ON CONFLICT (term_id,scope,resource_id) WHERE resolved_at IS NULL DO NOTHING
                """, UUID.randomUUID(), term, discrepancy.scope(), discrepancy.resourceId(), discrepancy.reason(),
                discrepancy.expected(), discrepancy.observed()) == 1;
    }

    public record Discrepancy(String scope, UUID resourceId, String reason, long expected, Long observed) {}
}
