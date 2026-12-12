package vn.sdu.analytics.adapters.persistence;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import vn.sdu.analytics.adapters.messaging.InboxEvent;

public final class AcademicProjection {
    private static final List<String> REGISTRATION_IDENTITY = List.of(
            "studentId", "termId", "sectionId", "courseId", "courseCode", "credits", "registeredAt");
    private static final List<String> TERM_WINDOW = List.of(
            "registrationOpenAt", "registrationCloseAt", "paymentDueAt", "feePolicyId", "unitPriceVnd",
            "readyAt", "openedAt");
    private final JdbcTemplate jdbc;

    public AcademicProjection(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String conflict(InboxEvent event, InboxRepository.Head head) {
        if (head == null || event.version() == head.version()) {
            return null;
        }
        var data = event.data();
        var previous = head.data();
        return switch (event.aggregateType()) {
            case "Section" -> "IMMUTABLE_SNAPSHOT_CONFLICT";
            case "Registration" -> matches(previous, data, REGISTRATION_IDENTITY)
                    && (event.version() > head.version()
                        ? pairVersion(data) > pairVersion(previous)
                        : pairVersion(data) < pairVersion(previous))
                    ? null : "REGISTRATION_STATE_CONFLICT";
            case "EnrollmentTerm" -> validTermTransition(previous, data, event.version() > head.version())
                    ? null : "TERM_LIFECYCLE_CONFLICT";
            default -> null;
        };
    }

    private static boolean validTermTransition(JsonNode previous, JsonNode data, boolean advances) {
        var older = advances ? previous : data;
        var newer = advances ? data : previous;
        return text(older, "status").equals("OPEN") && text(newer, "status").equals("CLOSED")
                && matches(previous, data, TERM_WINDOW);
    }

    public void apply(InboxEvent event) {
        switch (event.aggregateType()) {
            case "Student" -> student(event);
            case "Section" -> section(event);
            case "EnrollmentTerm" -> term(event);
            case "Registration" -> registration(event);
            default -> {
                // The full-state head remains the local effect for the other event groups in this batch.
            }
        }
    }

    private void student(InboxEvent event) {
        jdbc.update("""
                INSERT INTO student_projection (student_id,status,aggregate_version,payload_hash,updated_at)
                VALUES (?,?,?,?,?)
                ON CONFLICT (student_id) DO UPDATE SET status=EXCLUDED.status,
                    aggregate_version=EXCLUDED.aggregate_version,payload_hash=EXCLUDED.payload_hash,
                    updated_at=EXCLUDED.updated_at
                """, event.aggregateId(), text(event.data(), "status"), event.version(),
                event.dataHash(), OffsetDateTime.parse(event.occurredAt()));
    }

    private void section(InboxEvent event) {
        var data = event.data();
        jdbc.update("""
                INSERT INTO section_projection
                    (section_id,term_id,course_id,credits,capacity,snapshot_hash,aggregate_version)
                VALUES (?,?,?,?,?,?,?)
                """, event.aggregateId(), id(data, "termId"), id(data, "courseId"), data.required("credits").asInt(),
                data.required("capacity").asInt(), text(data, "snapshotHash"), event.version());
    }

    private void term(InboxEvent event) {
        var data = event.data();
        String status = text(data, "status");
        UUID closure = data.required("closureId").isNull() ? null : id(data, "closureId");
        jdbc.update("""
                INSERT INTO term_projection (term_id,lifecycle_status,aggregate_version,closure_id,
                    registration_close_at,payment_due_at,snapshot_status,updated_at)
                VALUES (?,?,?,?,?,?,'NOT_LOADED',?)
                ON CONFLICT (term_id) DO UPDATE SET lifecycle_status=EXCLUDED.lifecycle_status,
                    aggregate_version=EXCLUDED.aggregate_version,closure_id=EXCLUDED.closure_id,
                    updated_at=EXCLUDED.updated_at
                """, event.aggregateId(), status, event.version(), closure, date(data, "registrationCloseAt"),
                date(data, "paymentDueAt"), OffsetDateTime.parse(event.occurredAt()));
        if (closure != null) {
            jdbc.update("""
                    INSERT INTO term_closures
                        (term_id,closure_id,closed_at,expected_registration_count,expected_snapshot_hash)
                    VALUES (?,?,?,?,?)
                    """, event.aggregateId(), closure, date(data, "closedAt"),
                    data.required("registrationCount").asLong(), text(data, "snapshotHash"));
            jdbc.update("INSERT INTO snapshot_work (closure_id) VALUES (?)", closure);
        }
    }

    private void registration(InboxEvent event) {
        var data = event.data();
        jdbc.update("""
                INSERT INTO registration_projection (registration_id,student_id,term_id,section_id,course_id,
                    course_code,credits,status,aggregate_version,payload_hash,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT (registration_id) DO UPDATE SET status=EXCLUDED.status,
                    aggregate_version=EXCLUDED.aggregate_version,payload_hash=EXCLUDED.payload_hash,
                    updated_at=EXCLUDED.updated_at
                """, event.aggregateId(), id(data, "studentId"), id(data, "termId"), id(data, "sectionId"),
                id(data, "courseId"), text(data, "courseCode"), data.required("credits").asInt(),
                text(data, "status"), event.version(), event.dataHash(), OffsetDateTime.parse(event.occurredAt()));
    }

    private static boolean matches(JsonNode left, JsonNode right, List<String> fields) {
        return fields.stream().allMatch(field -> left.required(field).equals(right.required(field)));
    }

    private static long pairVersion(JsonNode data) {
        return data.required("enrollmentPairVersion").asLong();
    }

    private static String text(JsonNode data, String field) {
        return data.required(field).asString();
    }

    private static UUID id(JsonNode data, String field) {
        return UUID.fromString(text(data, field));
    }

    private static OffsetDateTime date(JsonNode data, String field) {
        return OffsetDateTime.parse(text(data, field));
    }
}
