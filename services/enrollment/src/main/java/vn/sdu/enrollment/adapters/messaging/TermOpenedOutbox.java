package vn.sdu.enrollment.adapters.messaging;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.enrollment.adapters.persistence.TermOpenRepository.Term;

@Component
public final class TermOpenedOutbox {
    private static final JsonMapper JSON = new JsonMapper();
    private final JdbcOperations jdbc;

    public TermOpenedOutbox(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    public void append(Term term, long version, OffsetDateTime openedAt, UUID correlation) {
        UUID eventId = UUID.randomUUID();
        String occurredAt = openedAt.toInstant().toString();
        var event = JSON.createObjectNode();
        event.put("eventId", eventId.toString());
        event.put("eventType", "TermRegistrationOpened.v1");
        event.put("occurredAt", occurredAt);
        event.put("correlationId", correlation.toString());
        event.putNull("causationId");
        event.put("aggregateType", "EnrollmentTerm");
        event.put("aggregateId", term.id().toString());
        event.put("aggregateVersion", version);
        event.put("producer", "enrollment-service");
        var data = event.putObject("data");
        data.put("termId", term.id().toString());
        data.put("status", "OPEN");
        data.put("termVersion", version);
        data.put("registrationOpenAt", term.openAt().toInstant().toString());
        data.put("registrationCloseAt", term.closeAt().toInstant().toString());
        data.put("paymentDueAt", term.dueAt().toInstant().toString());
        data.put("feePolicyId", term.feePolicyId().toString());
        data.put("unitPriceVnd", term.unitPrice());
        data.put("readyAt", term.readyAt().toInstant().toString());
        data.put("openedAt", occurredAt);
        data.putNull("closedAt");
        data.putNull("closureId");
        data.putNull("registrationCount");
        data.putNull("snapshotHash");
        jdbc.update("""
                INSERT INTO outbox_events (event_id,event_type,aggregate_type,aggregate_id,aggregate_version,routing_key,
                    correlation_id,payload,payload_hash,occurred_at,status,next_attempt_at)
                VALUES (?,'TermRegistrationOpened.v1','EnrollmentTerm',?,?,'university.enrollment.term-opened.v1',
                    ?,CAST(? AS jsonb),?,?,'PENDING',?)
                """, eventId, term.id(), version, correlation, JSON.writeValueAsString(event),
                InboxEventValidator.canonicalHash(event), openedAt, openedAt);
    }
}
