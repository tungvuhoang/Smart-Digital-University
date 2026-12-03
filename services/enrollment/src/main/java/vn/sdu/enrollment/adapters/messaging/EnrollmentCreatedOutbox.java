package vn.sdu.enrollment.adapters.messaging;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import vn.sdu.enrollment.adapters.persistence.RegistrationRepository.CancellableRegistration;
import vn.sdu.enrollment.adapters.persistence.RegistrationRepository.CancellationTarget;
import vn.sdu.enrollment.adapters.persistence.RegistrationRepository.Section;

@Component
public final class EnrollmentCreatedOutbox {
    private static final JsonMapper JSON = new JsonMapper();
    private final JdbcOperations jdbc;

    public EnrollmentCreatedOutbox(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    public void append(UUID registration, UUID student, Section section, long pairVersion, OffsetDateTime at, UUID correlation) {
        var data = registrationData(registration, student, section.term(), section.id(), section.course(),
                section.courseCode(), section.credits(), pairVersion, at);
        data.put("status", "ACTIVE");
        data.putNull("cancelledAt");
        append(registration, "EnrollmentCreated.v1", 1, "university.enrollment.created.v1", at, correlation, data);
    }

    public void appendCancelled(UUID registration, UUID student, CancellationTarget target, CancellableRegistration row,
                                long pairVersion, OffsetDateTime at, UUID correlation) {
        var data = registrationData(registration, student, target.term(), target.section(), row.course(),
                row.courseCode(), row.credits(), pairVersion, row.registeredAt());
        data.put("status", "CANCELLED");
        data.put("cancelledAt", at.toInstant().toString());
        append(registration, "EnrollmentCancelled.v1", 2, "university.enrollment.cancelled.v1", at, correlation, data);
    }

    private static ObjectNode registrationData(UUID registration, UUID student, UUID term, UUID section, UUID course,
                                               String courseCode, int credits, long pairVersion, OffsetDateTime registeredAt) {
        return JSON.createObjectNode()
                .put("registrationId", registration.toString())
                .put("studentId", student.toString())
                .put("termId", term.toString())
                .put("sectionId", section.toString())
                .put("courseId", course.toString())
                .put("courseCode", courseCode)
                .put("credits", credits)
                .put("enrollmentPairVersion", pairVersion)
                .put("registeredAt", registeredAt.toInstant().toString());
    }

    private void append(UUID registration, String type, int version, String route, OffsetDateTime at,
                        UUID correlation, ObjectNode data) {
        UUID eventId = UUID.randomUUID();
        var event = JSON.createObjectNode();
        event.put("eventId", eventId.toString());
        event.put("eventType", type);
        event.put("occurredAt", at.toInstant().toString());
        event.put("correlationId", correlation.toString());
        event.putNull("causationId");
        event.put("aggregateType", "Registration");
        event.put("aggregateId", registration.toString());
        event.put("aggregateVersion", version);
        event.put("producer", "enrollment-service");
        event.set("data", data);
        int written = jdbc.update("""
                INSERT INTO outbox_events(event_id,event_type,aggregate_type,aggregate_id,aggregate_version,routing_key,
                    correlation_id,payload,payload_hash,occurred_at,status,next_attempt_at)
                VALUES (?,?,'Registration',?,?,?,
                    ?,CAST(? AS jsonb),?,?,'PENDING',?)
                """, eventId, type, registration, version, route, correlation, JSON.writeValueAsString(event),
                InboxEventValidator.canonicalHash(event), at, at);
        if (written != 1) throw new IllegalStateException("Registration event was not persisted");
    }
}
