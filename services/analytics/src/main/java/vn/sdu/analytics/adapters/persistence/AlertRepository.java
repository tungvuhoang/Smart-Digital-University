package vn.sdu.analytics.adapters.persistence;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

final class AlertRepository {
    private final JdbcTemplate jdbc;

    AlertRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void open(String rule, String key, UUID student, UUID term, String severity, JsonNode evidence, OffsetDateTime at) {
        jdbc.update("""
                INSERT INTO alerts(alert_id,rule_code,rule_version,resource_key,student_id,term_id,severity,status,
                    evidence,detected_at,updated_at)
                SELECT ?,rule_code,rule_version,?,?,?,?,'OPEN',?::jsonb,?,? FROM alert_rules
                WHERE rule_code=? AND enabled AND rule_version=1
                ON CONFLICT (rule_code,resource_key) DO UPDATE SET
                    student_id=excluded.student_id,term_id=excluded.term_id,severity=excluded.severity,
                    status='OPEN',evidence=excluded.evidence,resolved_at=NULL,updated_at=excluded.updated_at,
                    detected_at=CASE WHEN alerts.status='RESOLVED' THEN excluded.detected_at ELSE alerts.detected_at END
                """, UUID.randomUUID(), key, student, term, severity, evidence.toString(), at, at, rule);
    }

    void resolve(String rule, String key, OffsetDateTime at) {
        jdbc.update("""
                UPDATE alerts SET status='RESOLVED',resolved_at=?,updated_at=?
                WHERE rule_code=? AND resource_key=? AND status='OPEN'
                """, at, at, rule, key);
    }
}
