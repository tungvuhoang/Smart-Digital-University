package vn.sdu.analytics.adapters.persistence;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import vn.sdu.analytics.adapters.messaging.InboxEvent;
import vn.sdu.analytics.domain.IntegrationFailureRule;

public final class IntegrationProjection {
    private static final String RULE = "INTEGRATION_FAILURE";
    private final JdbcTemplate jdbc;
    private final AlertRepository alerts;

    public IntegrationProjection(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        alerts = new AlertRepository(jdbc);
    }

    public String conflict(InboxEvent event, InboxRepository.Head head) {
        var data = event.data();
        String target = text(data,"target");
        String resource = text(data,"resourceKey");
        if (head != null) {
            var previous = head.data();
            if (!target.equals(text(previous,"target")) || !resource.equals(text(previous,"resourceKey")))
                return "INTEGRATION_TARGET_IDENTITY_CONFLICT";
            long desired = data.required("desiredVersion").asLong();
            long prior = previous.required("desiredVersion").asLong();
            if (event.version() > head.version() && desired < prior || event.version() < head.version() && desired > prior)
                return "INTEGRATION_DESIRED_VERSION_CONFLICT";
        }
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",row -> {}, "integration:" + target + ":" + resource);
        boolean collision = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM integration_projection WHERE target=? AND resource_key=? AND aggregate_id<>?)
                """,Boolean.class,target,resource,event.aggregateId()));
        return collision ? "INTEGRATION_TARGET_IDENTITY_CONFLICT" : null;
    }

    public void apply(InboxEvent event) {
        var data = event.data();
        String target = text(data,"target");
        String resource = text(data,"resourceKey");
        String status = text(data,"syncStatus");
        String code = data.required("lastErrorCode").asString(null);
        UUID student = optionalId(data,"studentId");
        UUID term = optionalId(data,"termId");
        long desired = data.required("desiredVersion").asLong();
        jdbc.update("""
                INSERT INTO integration_projection(aggregate_id,target,resource_key,desired_version,status_version,
                    sync_status,student_id,term_id,last_error_code,task_id,source_aggregate_id,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT (target,resource_key) DO UPDATE SET desired_version=excluded.desired_version,
                    status_version=excluded.status_version,sync_status=excluded.sync_status,student_id=excluded.student_id,
                    term_id=excluded.term_id,last_error_code=excluded.last_error_code,task_id=excluded.task_id,
                    source_aggregate_id=excluded.source_aggregate_id,updated_at=excluded.updated_at
                """,event.aggregateId(),target,resource,desired,event.version(),status,student,term,code,
                id(data,"taskId"),id(data,"sourceAggregateId"),OffsetDateTime.parse(text(data,"updatedAt")));
        String key = target + ":" + resource;
        var now = jdbc.queryForObject("SELECT clock_timestamp()",OffsetDateTime.class);
        if (IntegrationFailureRule.failed(status)) {
            var evidence = (ObjectNode) data.deepCopy();
            evidence.remove(java.util.List.of("studentId","termId"));
            alerts.open(RULE,key,student,term,IntegrationFailureRule.severity(target,code),evidence,now);
        } else if ("SUCCESS".equals(status) || "SUPERSEDED".equals(status)) {
            alerts.resolve(RULE,key,now);
        } else {
            jdbc.update("""
                    UPDATE alerts SET status='RESOLVED',resolved_at=?,updated_at=?
                    WHERE rule_code=? AND resource_key=? AND status='OPEN' AND (evidence->>'desiredVersion')::bigint<?
                    """,now,now,RULE,key,desired);
        }
    }

    private static String text(JsonNode data,String field) { return data.required(field).asString(); }
    private static UUID id(JsonNode data,String field) { return UUID.fromString(text(data,field)); }
    private static UUID optionalId(JsonNode data,String field) { return data.required(field).isNull() ? null : id(data,field); }
}
