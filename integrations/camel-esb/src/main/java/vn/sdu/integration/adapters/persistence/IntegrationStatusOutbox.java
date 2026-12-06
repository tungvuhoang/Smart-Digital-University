package vn.sdu.integration.adapters.persistence;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import vn.sdu.integration.domain.EventJson;

@Repository
public class IntegrationStatusOutbox {
    private final JdbcTemplate jdbc;

    public IntegrationStatusOutbox(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void enqueue(Status status) {
        UUID eventId = UUID.randomUUID();
        String timestamp = status.now().toInstant().toString();
        var envelope = EventJson.JSON.createObjectNode()
                .put("eventId", eventId.toString()).put("eventType", "IntegrationStatusChanged.v1")
                .put("occurredAt", timestamp).put("correlationId", status.correlation().toString())
                .put("causationId", status.cause().toString()).put("aggregateType", "IntegrationTargetState")
                .put("aggregateId", status.targetId().toString()).put("aggregateVersion", status.statusVersion())
                .put("producer", "integration-service");
        envelope.putObject("data").put("taskId", status.taskId().toString()).put("target", status.target())
                .put("resourceKey", status.resourceKey()).put("sourceAggregateId", status.sourceAggregate().toString())
                .put("studentId", uuidString(status.studentId())).put("termId", uuidString(status.termId()))
                .put("desiredVersion", status.desiredVersion()).put("statusVersion", status.statusVersion())
                .put("syncStatus", status.state()).put("lastErrorCode", status.error()).put("updatedAt", timestamp);
        byte[] bytes = EventJson.JSON.writeValueAsBytes(EventJson.canonical(envelope));
        jdbc.update("""
                INSERT INTO outbox_events(event_id,event_type,aggregate_type,aggregate_id,aggregate_version,
                    routing_key,correlation_id,payload,payload_hash,occurred_at,status,next_attempt_at)
                VALUES (?,'IntegrationStatusChanged.v1','IntegrationTargetState',?,?,
                    'university.integration.status-changed.v1',?,?::jsonb,?,?,'PENDING',?)
                """, eventId, status.targetId(), status.statusVersion(), status.correlation(),
                new String(bytes, StandardCharsets.UTF_8), EventJson.hash(bytes), status.now(), status.now());
    }

    private static String uuidString(UUID id) {
        return id == null ? null : id.toString();
    }

    public record Status(UUID targetId, UUID taskId, UUID cause, UUID correlation, String target, String resourceKey,
                         UUID sourceAggregate, UUID studentId, UUID termId, long desiredVersion, long statusVersion,
                         String state, String error, OffsetDateTime now) {}
}
