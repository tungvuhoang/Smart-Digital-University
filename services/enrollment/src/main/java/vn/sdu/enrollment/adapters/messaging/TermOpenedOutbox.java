package vn.sdu.enrollment.adapters.messaging;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import vn.sdu.enrollment.adapters.persistence.TermOpenRepository.Term;
import vn.sdu.enrollment.application.TermCloseService.Closed;

@Component
public final class TermOpenedOutbox {
    private static final JsonMapper JSON = new JsonMapper();
    private final JdbcOperations jdbc;

    public TermOpenedOutbox(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    public void append(Term term, long version, OffsetDateTime openedAt, UUID correlation) {
        var data = lifecycle(term, "OPEN", version);
        data.put("openedAt", openedAt.toInstant().toString());
        data.putNull("closedAt");
        data.putNull("closureId");
        data.putNull("registrationCount");
        data.putNull("snapshotHash");
        append(term.id(), "TermRegistrationOpened.v1", "university.enrollment.term-opened.v1", version, openedAt,
                correlation, data);
    }

    public void appendClosed(Closed closed, UUID correlation) {
        var term = closed.term();
        var data = lifecycle(term, "CLOSED", closed.version());
        if (term.openedAt() == null) data.putNull("openedAt");
        else data.put("openedAt", term.openedAt().toInstant().toString());
        data.put("closedAt", closed.closedAt().toInstant().toString());
        data.put("closureId", closed.closureId().toString());
        data.put("registrationCount", closed.registrationCount());
        data.put("snapshotHash", closed.snapshotHash());
        append(term.id(), "TermRegistrationClosed.v1", "university.enrollment.term-closed.v1", closed.version(),
                closed.closedAt(), correlation, data);
    }

    private static ObjectNode lifecycle(Term term, String status, long version) {
        return JSON.createObjectNode().put("termId", term.id().toString()).put("status", status)
                .put("termVersion", version)
                .put("registrationOpenAt", term.openAt().toInstant().toString())
                .put("registrationCloseAt", term.closeAt().toInstant().toString())
                .put("paymentDueAt", term.dueAt().toInstant().toString())
                .put("feePolicyId", term.feePolicyId().toString())
                .put("unitPriceVnd", term.unitPrice())
                .put("readyAt", term.readyAt().toInstant().toString());
    }

    private void append(UUID term, String type, String route, long version, OffsetDateTime at, UUID correlation, ObjectNode data) {
        UUID eventId = UUID.randomUUID();
        var event = JSON.createObjectNode();
        event.put("eventId", eventId.toString());
        event.put("eventType", type);
        event.put("occurredAt", at.toInstant().toString());
        event.put("correlationId", correlation.toString());
        event.putNull("causationId");
        event.put("aggregateType", "EnrollmentTerm");
        event.put("aggregateId", term.toString());
        event.put("aggregateVersion", version);
        event.put("producer", "enrollment-service");
        event.set("data", data);
        int written = jdbc.update("""
                INSERT INTO outbox_events (event_id,event_type,aggregate_type,aggregate_id,aggregate_version,routing_key,
                    correlation_id,payload,payload_hash,occurred_at,status,next_attempt_at)
                VALUES (?,?,'EnrollmentTerm',?,?,?,
                    ?,CAST(? AS jsonb),?,?,'PENDING',?)
                """, eventId, type, term, version, route, correlation, JSON.writeValueAsString(event),
                InboxEventValidator.canonicalHash(event), at, at);
        if (written != 1) throw new IllegalStateException("Term lifecycle event was not persisted");
    }
}
