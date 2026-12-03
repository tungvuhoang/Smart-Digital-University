package vn.sdu.enrollment.adapters.messaging;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.enrollment.adapters.persistence.ReadinessConditions;

final class TermReadiness {
    static final String UNEXPECTED_SECTION = "UNEXPECTED_MANIFEST_SECTION";
    static final String SECTION_MISMATCH = "MANIFEST_SNAPSHOT_MISMATCH";
    private static final String SECTION_ROUTE = "university.catalog.section-published.v1";
    private static final String READY_TYPE = "TermRegistrationReady.v1";
    private static final String READY_ROUTE = "university.enrollment.term-ready.v1";
    private static final JsonMapper JSON = new JsonMapper();

    private final JdbcOperations jdbc;

    TermReadiness(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    void checkManifestSection(InboxEvent section, String hash) {
        var conflicts = jdbc.queryForList("""
                SELECT CASE WHEN m.section_id IS NULL THEN ? ELSE ? END
                FROM enrollment_terms t LEFT JOIN term_manifest_sections m ON m.term_id=t.term_id AND m.section_id=?
                WHERE t.term_id=? AND (m.section_id IS NULL OR m.expected_version<>? OR m.expected_snapshot_hash<>?)
                """, String.class, UNEXPECTED_SECTION, SECTION_MISMATCH, section.aggregateId(), section.termId(),
                section.version(), hash);
        if (!conflicts.isEmpty()) throw new InboxHandler.Rejected(conflicts.getFirst());
    }

    // A snapshot delivered before its manifest can only be checked against the manifest now.
    void quarantineConflictingProjections(InboxEvent manifest) {
        var conflicts = jdbc.query("""
                SELECT p.section_id, CASE WHEN m.section_id IS NULL THEN ? ELSE ? END AS reason,
                    source.event_id, source.payload_hash
                FROM catalog_projection p
                LEFT JOIN term_manifest_sections m ON m.term_id=p.term_id AND m.section_id=p.section_id
                LEFT JOIN LATERAL (
                    SELECT i.event_id,i.payload_hash FROM inbox_events i
                    WHERE i.consumer_name=? AND i.producer='catalog-service' AND i.aggregate_type='Section'
                        AND i.aggregate_id=p.section_id AND i.aggregate_version=p.snapshot_version AND i.outcome='APPLIED'
                    ORDER BY i.processed_at,i.event_id LIMIT 1
                ) source ON TRUE
                WHERE p.term_id=? AND (m.section_id IS NULL OR m.expected_version<>p.snapshot_version
                    OR m.expected_snapshot_hash<>p.snapshot_hash)
                ORDER BY p.section_id
                """, (row, index) -> new ProjectionConflict(row.getObject("section_id", UUID.class),
                row.getString("reason"), row.getObject("event_id", UUID.class), row.getString("payload_hash")),
                UNEXPECTED_SECTION, SECTION_MISMATCH, InboxEventValidator.QUEUE, manifest.termId());
        for (var conflict : conflicts) {
            UUID eventId = conflict.eventId() == null ? manifest.eventId() : conflict.eventId();
            String hash = conflict.payloadHash() == null ? manifest.envelopeHash() : conflict.payloadHash();
            String route = conflict.eventId() == null ? "university.catalog.term-prepared.v1" : SECTION_ROUTE;
            InboxProcessor.insertQuarantine(jdbc, eventId, route, hash, conflict.reason());
            block(manifest.termId(), "SECTION", conflict.sectionId(), conflict.reason(), eventId, hash);
        }
    }

    void block(UUID term, String scope, UUID resource, String reason, UUID eventId, String hash) {
        jdbc.update("""
                INSERT INTO integrity_blocks (block_id,term_id,scope,resource_id,reason,evidence)
                VALUES (?,?,?,?,?,jsonb_build_object('eventId',CAST(? AS uuid),'payloadHash',CAST(? AS text)))
                ON CONFLICT (term_id,scope,resource_id) WHERE resolved_at IS NULL DO NOTHING
                """, UUID.randomUUID(), term, scope, resource, reason, eventId, hash);
    }

    // The inbox already holds the term advisory lock and the exclusive term row lock, when present.
    void evaluate(InboxEvent trigger) {
        List<ReadyTerm> ready = jdbc.query("""
                WITH stamp AS MATERIALIZED (SELECT clock_timestamp() AS ready_at)
                UPDATE enrollment_terms t SET lifecycle_status='READY',lifecycle_version=t.lifecycle_version+1,
                    ready_at=stamp.ready_at,updated_at=stamp.ready_at
                FROM stamp
                WHERE t.term_id=? AND t.lifecycle_status='PREPARING'
                    AND NOT (%s) AND (%s)
                RETURNING t.lifecycle_version,t.registration_open_at,t.registration_close_at,t.payment_due_at,
                    t.fee_policy_id,t.unit_price_vnd,t.ready_at
                """.formatted(ReadinessConditions.BLOCKED, ReadinessConditions.COMPLETE),
                (row, index) -> new ReadyTerm(row.getLong(1), row.getObject(2, OffsetDateTime.class),
                row.getObject(3, OffsetDateTime.class), row.getObject(4, OffsetDateTime.class),
                row.getObject(5, UUID.class), row.getLong(6), row.getObject(7, OffsetDateTime.class)), trigger.termId());
        if (!ready.isEmpty()) appendReady(trigger, ready.getFirst());
    }

    private void appendReady(InboxEvent trigger, ReadyTerm ready) {
        UUID id = UUID.randomUUID();
        String readyAt = ready.readyAt().toInstant().toString();
        var event = JSON.createObjectNode();
        event.put("eventId", id.toString());
        event.put("eventType", READY_TYPE);
        event.put("occurredAt", readyAt);
        event.put("correlationId", trigger.correlationId().toString());
        event.put("causationId", trigger.eventId().toString());
        event.put("aggregateType", "EnrollmentTerm");
        event.put("aggregateId", trigger.termId().toString());
        event.put("aggregateVersion", ready.version());
        event.put("producer", "enrollment-service");
        var data = event.putObject("data");
        data.put("termId", trigger.termId().toString());
        data.put("status", "READY");
        data.put("termVersion", ready.version());
        data.put("registrationOpenAt", ready.open().toInstant().toString());
        data.put("registrationCloseAt", ready.close().toInstant().toString());
        data.put("paymentDueAt", ready.due().toInstant().toString());
        data.put("feePolicyId", ready.feePolicy().toString());
        data.put("unitPriceVnd", ready.unitPrice());
        data.put("readyAt", readyAt);
        data.putNull("openedAt");
        data.putNull("closedAt");
        data.putNull("closureId");
        data.putNull("registrationCount");
        data.putNull("snapshotHash");
        jdbc.update("""
                INSERT INTO outbox_events (event_id,event_type,aggregate_type,aggregate_id,aggregate_version,routing_key,
                    correlation_id,payload,payload_hash,occurred_at,status,next_attempt_at)
                VALUES (?,?,'EnrollmentTerm',?,?,?,?,CAST(? AS jsonb),?,?,'PENDING',?)
                """, id, READY_TYPE, trigger.termId(), ready.version(), READY_ROUTE, trigger.correlationId(),
                JSON.writeValueAsString(event), InboxEventValidator.canonicalHash(event), ready.readyAt(), ready.readyAt());
    }

    private record ProjectionConflict(UUID sectionId, String reason, UUID eventId, String payloadHash) {}

    private record ReadyTerm(long version, OffsetDateTime open, OffsetDateTime close, OffsetDateTime due,
                             UUID feePolicy, long unitPrice, OffsetDateTime readyAt) {}
}
