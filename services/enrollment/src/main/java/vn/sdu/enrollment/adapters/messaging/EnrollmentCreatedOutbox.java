package vn.sdu.enrollment.adapters.messaging;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.enrollment.adapters.persistence.RegistrationRepository.Section;

@Component
public final class EnrollmentCreatedOutbox {
    private static final JsonMapper JSON = new JsonMapper();
    private final JdbcOperations jdbc;

    public EnrollmentCreatedOutbox(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    public void append(UUID registration, UUID student, Section section, long pairVersion, OffsetDateTime at, UUID correlation) {
        UUID eventId = UUID.randomUUID();
        String occurredAt = at.toInstant().toString();
        var event = JSON.createObjectNode();
        event.put("eventId", eventId.toString());
        event.put("eventType", "EnrollmentCreated.v1");
        event.put("occurredAt", occurredAt);
        event.put("correlationId", correlation.toString());
        event.putNull("causationId");
        event.put("aggregateType", "Registration");
        event.put("aggregateId", registration.toString());
        event.put("aggregateVersion", 1);
        event.put("producer", "enrollment-service");
        var data = event.putObject("data");
        data.put("registrationId", registration.toString());
        data.put("studentId", student.toString());
        data.put("termId", section.term().toString());
        data.put("sectionId", section.id().toString());
        data.put("courseId", section.course().toString());
        data.put("courseCode", section.courseCode());
        data.put("credits", section.credits());
        data.put("status", "ACTIVE");
        data.put("enrollmentPairVersion", pairVersion);
        data.put("registeredAt", occurredAt);
        data.putNull("cancelledAt");
        int written = jdbc.update("""
                INSERT INTO outbox_events(event_id,event_type,aggregate_type,aggregate_id,aggregate_version,routing_key,
                    correlation_id,payload,payload_hash,occurred_at,status,next_attempt_at)
                VALUES (?,'EnrollmentCreated.v1','Registration',?,1,'university.enrollment.created.v1',
                    ?,CAST(? AS jsonb),?,?,'PENDING',?)
                """, eventId, registration, correlation, JSON.writeValueAsString(event),
                InboxEventValidator.canonicalHash(event), at, at);
        if (written != 1) throw new IllegalStateException("EnrollmentCreated was not persisted");
    }
}
