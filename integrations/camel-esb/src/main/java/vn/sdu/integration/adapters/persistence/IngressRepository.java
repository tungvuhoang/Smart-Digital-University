package vn.sdu.integration.adapters.persistence;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import vn.sdu.integration.application.IntegrationEvent;

@Repository
public class IngressRepository {
    private static final String CONSUMER = "sdu-event-ingress";
    private final JdbcTemplate jdbc;

    public IngressRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void configureTransaction() {
        jdbc.execute("SET LOCAL lock_timeout = '1s'");
        jdbc.execute("SET LOCAL statement_timeout = '3s'");
    }

    public void lock(String scope, String id) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", rows -> {},
                "sdu:integration:" + scope + ":" + id);
    }

    public String envelopeHash(UUID eventId) {
        return jdbc.query("""
                SELECT payload_hash FROM inbox_events WHERE consumer_name=? AND event_id=?
                """, rows -> rows.next() ? rows.getString(1) : null, CONSUMER, eventId);
    }

    public boolean hasVersionConflict(IntegrationEvent event) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM inbox_events WHERE consumer_name=? AND aggregate_type=?
                        AND aggregate_id=? AND aggregate_version=? AND data_hash<>?
                    UNION ALL
                    SELECT 1 FROM inbox_events WHERE consumer_name=? AND target=?
                        AND resource_key=? AND desired_version=? AND data_hash<>?
                )
                """, Boolean.class, CONSUMER, event.aggregateType(), event.aggregateId(),
                event.aggregateVersion(), event.dataHash(), CONSUMER, event.target(), event.resourceKey(),
                event.desiredVersion(), event.dataHash()));
    }

    public Head head(IntegrationEvent event) {
        return jdbc.query("""
                SELECT target_state_id,desired_version,status_version FROM target_state
                WHERE target=? AND resource_key=? FOR UPDATE
                """, rows -> rows.next() ? new Head(rows.getObject("target_state_id", UUID.class),
                rows.getLong("desired_version"), rows.getLong("status_version")) : null,
                event.target(), event.resourceKey());
    }

    public void receipt(IntegrationEvent event, String outcome) {
        jdbc.update("""
                INSERT INTO inbox_events(consumer_name,event_id,event_type,payload_hash,outcome,aggregate_type,
                    aggregate_id,aggregate_version,target,resource_key,desired_version,data_hash)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """, CONSUMER, event.eventId(), event.eventType(), event.envelopeHash(), outcome,
                event.aggregateType(), event.aggregateId(), event.aggregateVersion(), event.target(),
                event.resourceKey(), event.desiredVersion(), event.dataHash());
    }

    public void apply(IntegrationEvent event, UUID targetId, UUID taskId, long statusVersion, OffsetDateTime updatedAt) {
        jdbc.update("""
                INSERT INTO target_state(target_state_id,target,resource_key,student_id,term_id,source_aggregate_id,
                    desired_version,desired_state,desired_payload,desired_payload_hash,sync_status,status_version,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?::jsonb,?,'PENDING',?,?)
                ON CONFLICT (target,resource_key) DO UPDATE SET student_id=excluded.student_id,term_id=excluded.term_id,
                    source_aggregate_id=excluded.source_aggregate_id,desired_version=excluded.desired_version,
                    desired_state=excluded.desired_state,desired_payload=excluded.desired_payload,
                    desired_payload_hash=excluded.desired_payload_hash,sync_status=excluded.sync_status,
                    status_version=excluded.status_version,updated_at=excluded.updated_at
                """, targetId, event.target(), event.resourceKey(), event.studentId(), event.termId(),
                event.aggregateId(), event.desiredVersion(), event.desiredState(), event.payload(), event.dataHash(),
                statusVersion, updatedAt);
        jdbc.update("""
                UPDATE integration_tasks SET status='SUPERSEDED',updated_at=?,completed_at=?
                WHERE target=? AND resource_key=? AND desired_version<?
                    AND status IN ('PENDING','RETRYING','FAILED','FAILED_NONRETRYABLE')
                """, updatedAt, updatedAt, event.target(), event.resourceKey(), event.desiredVersion());
        jdbc.update("""
                INSERT INTO integration_tasks(task_id,event_id,correlation_id,target,operation,aggregate_id,
                    resource_key,desired_version,status,request_payload,request_hash,status_version)
                VALUES (?,?,?,?,?,?,?,?,'PENDING',?::jsonb,?,?)
                """, taskId, event.eventId(), event.correlationId(), event.target(), event.operation(),
                event.aggregateId(), event.resourceKey(), event.desiredVersion(), event.payload(), event.dataHash(),
                statusVersion);
        jdbc.update("UPDATE target_state SET active_task_id=? WHERE target_state_id=?", taskId, targetId);
    }

    public OffsetDateTime now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
    }

    public void enqueueStatus(UUID eventId, UUID targetId, UUID correlationId, long statusVersion,
                              String payload, String hash, OffsetDateTime occurredAt) {
        jdbc.update("""
                INSERT INTO outbox_events(event_id,event_type,aggregate_type,aggregate_id,aggregate_version,
                    routing_key,correlation_id,payload,payload_hash,occurred_at,status,next_attempt_at)
                VALUES (?,'IntegrationStatusChanged.v1','IntegrationTargetState',?,?,
                    'university.integration.status-changed.v1',?,?::jsonb,?,?,'PENDING',?)
                """, eventId, targetId, statusVersion, correlationId, payload, hash, occurredAt, occurredAt);
    }

    public void quarantine(UUID eventId, String source, String route, String hash, String code) {
        jdbc.update("""
                INSERT INTO dead_messages(dead_message_id,event_id,source_queue,routing_key,payload_hash,error_code,status)
                VALUES (?,?,?,?,?,?,'OPEN')
                """, UUID.randomUUID(), eventId, source, route, hash, code);
    }

    public record Head(UUID id, long desiredVersion, long statusVersion) {}
}
