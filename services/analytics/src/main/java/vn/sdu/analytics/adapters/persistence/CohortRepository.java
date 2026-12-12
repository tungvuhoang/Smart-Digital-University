package vn.sdu.analytics.adapters.persistence;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.analytics.domain.AcademicRule;
import vn.sdu.analytics.domain.ActiveCohort;

public final class CohortRepository {
    private static final JsonMapper JSON = new JsonMapper();
    private final JdbcTemplate jdbc;

    public CohortRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void capture(UUID term, UUID closure, ActiveCohort cohort) {
        var asOf = OffsetDateTime.ofInstant(cohort.asOf(),ZoneOffset.UTC);
        jdbc.update("""
                INSERT INTO term_cohorts(term_id,cohort_id,cohort_as_of,expected_count,cohort_hash,status)
                VALUES (?,?,?,?,?,'COMPLETE')
                """,term,cohort.id(),asOf,cohort.members().size(),hash(cohort));
        jdbc.batchUpdate("INSERT INTO term_cohort_students(cohort_id,student_id) VALUES (?,?)",
                cohort.members(),100,(ps,student)-> {ps.setObject(1,cohort.id()); ps.setObject(2,student);});
        jdbc.update("UPDATE term_projection SET cohort_as_of=? WHERE term_id=? AND closure_id=?",asOf,term,closure);
        var thresholds = jdbc.queryForList("""
                SELECT (configuration->>'threshold')::int FROM alert_rules WHERE rule_code='LOW_CREDITS'
                AND rule_version=1 AND enabled
                """,Integer.class);
        if (thresholds.isEmpty()) return;
        int threshold = thresholds.getFirst();
        var totals = jdbc.query("""
                SELECT s.student_id,coalesce(sum(r.credits),0) FROM term_cohort_students s
                LEFT JOIN final_term_registrations r ON r.student_id=s.student_id AND r.closure_id=?
                WHERE s.cohort_id=? GROUP BY s.student_id
                """,(rs,i)->new Credits(rs.getObject(1,UUID.class),rs.getInt(2)),closure,cohort.id());
        for (var total : totals) {
            if (!AcademicRule.lowCredits(total.credits(),threshold)) continue;
            var evidence = JSON.createObjectNode().put("termId",term.toString()).put("closureId",closure.toString())
                    .put("studentId",total.student().toString()).put("activeCredits",total.credits())
                    .put("threshold",threshold).put("cohortAsOf",cohort.asOf().toString());
            jdbc.update("""
                    INSERT INTO alerts(alert_id,rule_code,rule_version,resource_key,student_id,term_id,severity,status,
                        evidence,detected_at,updated_at) VALUES (?,'LOW_CREDITS',1,?,?,?,'WARNING','OPEN',
                        ?::jsonb,statement_timestamp(),statement_timestamp())
                    """,UUID.randomUUID(),total.student()+":"+term,total.student(),term,evidence.toString());
        }
    }

    private static String hash(ActiveCohort cohort) {
        var body = JSON.createObjectNode().put("asOf",cohort.asOf().toString()).put("cohortId",cohort.id().toString());
        var students = body.putArray("students");
        cohort.members().forEach(id -> students.addObject().put("studentId",id.toString()));
        body.put("totalStudents",cohort.members().size());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(body)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private record Credits(UUID student,int credits) {}
}
