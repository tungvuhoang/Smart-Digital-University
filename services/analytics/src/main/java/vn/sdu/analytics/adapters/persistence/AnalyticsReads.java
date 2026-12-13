package vn.sdu.analytics.adapters.persistence;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.analytics.application.AnalyticsVisibility;
import vn.sdu.analytics.application.DashboardFreshness;
import vn.sdu.analytics.application.DashboardFreshness.OperationalEvidence;

import static vn.sdu.analytics.application.AnalyticsVisibility.*;

@Repository
public class AnalyticsReads {
    private static final JsonMapper JSON = new JsonMapper();
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private final NamedParameterJdbcTemplate namedJdbc;

    public AnalyticsReads(JdbcTemplate jdbc) {
        namedJdbc = new NamedParameterJdbcTemplate(jdbc);
    }

    public Dashboard dashboard(UUID termId, List<AnalyticsVisibility> roles) {
        var parameters = new MapSqlParameterSource("term", termId)
                .addValue("academic", roles.contains(ACADEMIC_ADMIN))
                .addValue("financial", roles.contains(FINANCE_ADMIN))
                .addValue("integration", roles.contains(SYSTEM_ADMIN));
        // One PostgreSQL statement shares the READ COMMITTED snapshot across all authorized sections.
        return namedJdbc.queryForObject("""
                WITH observation AS (
                    SELECT statement_timestamp() AS as_of
                ), context AS (
                    SELECT o.as_of, t.term_id, t.lifecycle_status, t.closure_id, t.registration_close_at,
                        (c.closure_id IS NOT NULL AND t.snapshot_status='VERIFIED') AS verified,
                        (cohort.status='COMPLETE' AND cohort.cohort_as_of=t.cohort_as_of
                            AND recovery.mode IS DISTINCT FROM 'RESTORE_PENDING') AS cohort_complete,
                        EXISTS (SELECT 1 FROM analytics_baseline
                                WHERE certified_at<=o.as_of
                                AND (recovery.mode IS DISTINCT FROM 'RESTORED'
                                     OR certified_at>=recovery.recorded_at))
                            AND recovery.mode IS DISTINCT FROM 'RESTORE_PENDING' AS baseline,
                        EXISTS (SELECT 1 FROM analytics_recovery_gap WHERE repaired_by IS NULL) AS gap,
                        s.valid, s.observed_at, s.ready_depth>0 OR s.unacked_depth>0 AS backlog,
                        s.last_verified_empty_at
                    FROM observation o
                    LEFT JOIN term_projection t ON t.term_id=:term
                    LEFT JOIN term_closures c ON c.term_id=t.term_id AND c.closure_id=t.closure_id
                    LEFT JOIN term_cohorts cohort ON cohort.term_id=t.term_id
                    LEFT JOIN analytics_operational_sample s ON s.singleton
                    LEFT JOIN LATERAL (
                        SELECT mode, recorded_at FROM analytics_capture_authorization
                        ORDER BY authorization_id DESC LIMIT 1
                    ) recovery ON true
                )
                SELECT p.*,
                    a.registrations, a.credits, a.low_credit_alerts,
                    f.issued, f.paid, f.issued_amount, f.paid_amount, f.overdue,
                    i.pending_tasks, i.successful_tasks, i.failed_tasks
                FROM context p
                LEFT JOIN LATERAL (
                    SELECT count(*) AS registrations, coalesce(sum(r.credits),0) AS credits,
                        (SELECT count(*) FROM alerts WHERE term_id=p.term_id
                            AND rule_code='LOW_CREDITS' AND status='OPEN') AS low_credit_alerts
                    FROM (
                        SELECT credits FROM registration_projection
                            WHERE p.lifecycle_status='OPEN' AND term_id=p.term_id AND status='ACTIVE'
                        UNION ALL
                        SELECT credits FROM final_term_registrations
                            WHERE p.verified AND closure_id=p.closure_id
                    ) r
                    HAVING :academic AND ((p.lifecycle_status='OPEN' AND p.baseline)
                        OR (p.verified AND p.cohort_complete))
                ) a ON true
                LEFT JOIN LATERAL (
                    SELECT count(*) AS issued, count(*) FILTER (WHERE status='PAID') AS paid,
                        coalesce(sum(amount_vnd),0) AS issued_amount,
                        coalesce(sum(amount_vnd) FILTER (WHERE status='PAID'),0) AS paid_amount,
                        count(*) FILTER (WHERE status='ISSUED' AND due_at<=p.as_of) AS overdue
                    FROM invoice_projection WHERE term_id=p.term_id AND status IN ('ISSUED','PAID')
                    HAVING :financial AND p.term_id IS NOT NULL AND p.baseline
                ) f ON true
                LEFT JOIN LATERAL (
                    SELECT count(*) FILTER (WHERE sync_status IN ('PENDING','PROCESSING','RETRYING')) AS pending_tasks,
                        count(*) FILTER (WHERE sync_status='SUCCESS') AS successful_tasks,
                        count(*) FILTER (WHERE sync_status IN ('FAILED','FAILED_NONRETRYABLE')) AS failed_tasks
                    FROM integration_projection WHERE term_id=p.term_id
                    HAVING :integration AND p.term_id IS NOT NULL AND p.baseline
                ) i ON true
                """, parameters, (row, index) -> readDashboard(row, termId));
    }

    public AlertPage alerts(List<String> rules, UUID term, String status, long page, int size) {
        if (rules.isEmpty()) return new AlertPage(List.of(), page, size, 0, 0);
        var parameters = new MapSqlParameterSource().addValue("rules", rules)
                .addValue("term", term).addValue("status", status)
                .addValue("size", size).addValue("offset", Math.multiplyExact(page, size));
        ResultSetExtractor<AlertPage> extractor = rows -> readPage(rows, page, size);
        return namedJdbc.query("""
                WITH matching AS (
                    SELECT alert_id,rule_code,rule_version,student_id,term_id,severity,status,evidence,
                        detected_at,resolved_at
                    FROM alerts WHERE rule_code IN (:rules)
                        AND (CAST(:term AS uuid) IS NULL OR term_id=CAST(:term AS uuid))
                        AND (CAST(:status AS varchar) IS NULL OR status=CAST(:status AS varchar))
                ), selected AS (
                    SELECT * FROM matching ORDER BY detected_at DESC, alert_id DESC LIMIT :size OFFSET :offset
                )
                SELECT (SELECT count(*) FROM matching) AS total, a.*
                FROM (VALUES (1)) AS metadata(anchor) LEFT JOIN selected a ON true
                ORDER BY a.detected_at DESC, a.alert_id DESC
                """, parameters, extractor);
    }

    private static Dashboard readDashboard(ResultSet row, UUID termId) throws SQLException {
        Instant asOf = instant(row, "as_of");
        if (row.getObject("term_id", UUID.class) == null) {
            return new Dashboard(termId, asOf, DashboardFreshness.INCOMPLETE, false, null, null, null);
        }
        var evidence = new OperationalEvidence(row.getBoolean("baseline"), row.getBoolean("gap"),
                row.getBoolean("valid"), instant(row, "observed_at"), row.getBoolean("backlog"),
                instant(row, "last_verified_empty_at"));
        boolean verified = row.getBoolean("verified");
        boolean closingRequired = "CLOSED".equals(row.getString("lifecycle_status"))
                || !asOf.isBefore(instant(row, "registration_close_at"));
        boolean complete = !closingRequired || verified && row.getBoolean("cohort_complete");
        var academic = row.getObject("registrations") == null ? null : new Academic(count(row, "registrations"),
                count(row, "credits"), count(row, "low_credit_alerts"));
        var financial = row.getObject("issued") == null ? null : new Financial(count(row, "issued"),
                count(row, "paid"), row.getBigDecimal("issued_amount").toBigIntegerExact().toString(),
                row.getBigDecimal("paid_amount").toBigIntegerExact().toString(), count(row, "overdue"));
        var integration = row.getObject("pending_tasks") == null ? null : new Integration(count(row, "pending_tasks"),
                count(row, "successful_tasks"), count(row, "failed_tasks"));
        return new Dashboard(termId, asOf, DashboardFreshness.assess(asOf, complete, evidence),
                verified, academic, financial, integration);
    }

    private static AlertPage readPage(ResultSet rows, long page, int size) throws SQLException {
        if (!rows.next()) throw new SQLException("Alert list returned no page metadata");
        long total = count(rows, "total");
        var items = new ArrayList<Alert>();
        do {
            UUID id = rows.getObject("alert_id", UUID.class);
            if (id != null) items.add(new Alert(id, rows.getString("rule_code"), count(rows, "rule_version"),
                    rows.getObject("student_id", UUID.class), rows.getObject("term_id", UUID.class),
                    rows.getString("severity"), rows.getString("status"),
                    JSON.readTree(rows.getString("evidence")), instant(rows, "detected_at"), instant(rows, "resolved_at")));
        } while (rows.next());
        return new AlertPage(items, page, size, total, Math.ceilDiv(total, size));
    }

    private static long count(ResultSet row, String column) throws SQLException {
        return bounded(row.getLong(column));
    }

    private static long bounded(long value) {
        if (value < 0 || value > MAX_SAFE_INTEGER) throw new IllegalStateException("Analytics count outside contract");
        return value;
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Dashboard(UUID termId, Instant asOf, DashboardFreshness freshnessStatus, boolean snapshotComplete,
                            Academic academic, Financial financial, Integration integration) {}
    public record Academic(long activeRegistrations, long totalRegisteredCredits, long lowCreditAlerts) {}
    public record Financial(long issuedInvoices, long paidInvoices, String issuedAmountVnd, String paidAmountVnd,
                            long overdueInvoices) {}
    public record Integration(long pendingTasks, long successfulTasks, long failedTasks) {}
    public record Alert(UUID alertId, String ruleCode, long ruleVersion, UUID studentId, UUID termId,
                        String severity, String status, JsonNode evidence, Instant detectedAt, Instant resolvedAt) {}
    public record AlertPage(List<Alert> items, long page, int size, long totalElements, long totalPages) {}
}
