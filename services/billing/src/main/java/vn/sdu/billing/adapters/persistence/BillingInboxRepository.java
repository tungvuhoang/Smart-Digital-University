package vn.sdu.billing.adapters.persistence;

import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import vn.sdu.billing.adapters.messaging.InboxEvent;
import vn.sdu.billing.domain.EnrollmentLifecycle;

public final class BillingInboxRepository {
    private final JdbcTemplate jdbc;

    public BillingInboxRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void limits() {
        jdbc.execute("SET LOCAL lock_timeout = '1s'");
        jdbc.execute("SET LOCAL statement_timeout = '3s'");
    }

    public void lock(String scope, UUID id) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", rows -> {}, "sdu:billing:" + scope + ":" + id);
    }

    public String receipt(String consumer, UUID event) {
        return jdbc.queryForList("SELECT payload_hash FROM inbox_events WHERE consumer_name=? AND event_id=?",
                String.class, consumer, event).stream().findFirst().orElse(null);
    }

    public String fingerprint(String consumer, InboxEvent event) {
        return jdbc.queryForList("""
                SELECT data_hash FROM inbox_events WHERE consumer_name=? AND producer=? AND aggregate_type=?
                    AND aggregate_id=? AND aggregate_version=? LIMIT 1
                """, String.class, consumer, event.producer(), event.aggregateType(), event.aggregateId(), event.version())
                .stream().findFirst().orElse(null);
    }

    public void receipt(String consumer, InboxEvent event, String outcome) {
        jdbc.update("""
                INSERT INTO inbox_events(consumer_name,event_id,event_type,payload_hash,outcome,producer,
                    aggregate_type,aggregate_id,aggregate_version,data_hash) VALUES (?,?,?,?,?,?,?,?,?,?)
                """, consumer, event.eventId(), event.type(), event.envelopeHash(), outcome, event.producer(),
                event.aggregateType(), event.aggregateId(), event.version(), event.dataHash());
    }

    public int quarantine(String consumer, UUID event, String route, String hash, String reason) {
        return jdbc.update("""
                INSERT INTO dead_messages(dead_message_id,event_id,source_queue,routing_key,payload_hash,error_code)
                VALUES (?,?,?,?,?,?) ON CONFLICT (source_queue,payload_hash,error_code) DO NOTHING
                """, UUID.randomUUID(), event, consumer, route != null && route.length() <= 200 ? route : null,
                hash, reason);
    }

    public Term lockTerm(UUID term) {
        lock("term", term);
        return jdbc.query("""
                SELECT lifecycle_data::text,snapshot_status FROM billing_term_state WHERE term_id=? FOR UPDATE
                """, (row, index) -> new Term(EnrollmentLifecycle.persisted(row.getString(1)), row.getString(2)), term)
                .stream().findFirst().orElse(null);
    }

    public void putTerm(EnrollmentLifecycle term) {
        jdbc.update("""
                INSERT INTO billing_term_state(term_id,registration_status,registration_version,closure_id,
                    payment_due_at,lifecycle_data) VALUES (?,?,?,?,?,CAST(? AS jsonb))
                ON CONFLICT (term_id) DO UPDATE SET registration_status=excluded.registration_status,
                    registration_version=excluded.registration_version,closure_id=excluded.closure_id,
                    payment_due_at=excluded.payment_due_at,lifecycle_data=excluded.lifecycle_data
                """, term.termId(), term.status(), term.version(), term.closureId(), term.dueAt().atOffset(ZoneOffset.UTC), term.json());
    }

    public FrozenFee frozenFee(UUID term) {
        return jdbc.query("SELECT fee_policy_id,unit_price_vnd FROM term_fee_policies WHERE term_id=? AND status='FROZEN'",
                (row, index) -> new FrozenFee(row.getObject(1, UUID.class), row.getLong(2)), term)
                .stream().findFirst().orElse(null);
    }

    public Registration lockRegistration(UUID id) {
        return jdbc.query("""
                SELECT registration_id,student_id,term_id,section_id,course_id,course_code,credits,status,
                    aggregate_version FROM enrollment_projection WHERE registration_id=? FOR UPDATE
                """, (row, index) -> new Registration(row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                row.getObject(3, UUID.class), row.getObject(4, UUID.class), row.getObject(5, UUID.class),
                row.getString(6), row.getInt(7), row.getString(8), row.getLong(9)), id).stream().findFirst().orElse(null);
    }

    public void project(Registration registration, String dataHash) {
        jdbc.update("""
                INSERT INTO enrollment_projection(registration_id,student_id,term_id,section_id,course_id,course_code,
                    credits,status,aggregate_version,payload_hash) VALUES (?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT (registration_id) DO UPDATE SET status=excluded.status,
                    aggregate_version=excluded.aggregate_version,payload_hash=excluded.payload_hash,updated_at=clock_timestamp()
                """, registration.id(), registration.student(), registration.term(), registration.section(), registration.course(),
                registration.code(), registration.credits(), registration.status(), registration.version(), dataHash);
    }

    public void snapshotDiscrepancy(InboxEvent event, UUID closure, String reason) {
        jdbc.update("""
                INSERT INTO audit_records(audit_id,actor_issuer,actor_subject,action,resource_id,correlation_id,
                    outcome,reason,metadata)
                VALUES (?,'urn:sdu:billing','billing-inbox','FINALIZATION_SNAPSHOT_DISCREPANCY',?,?,
                    'DISCREPANCY',?,jsonb_build_object('termId',?::uuid,'closureId',?::uuid,'eventId',?::uuid,
                        'eventType',?::text,'eventVersion',?::bigint))
                """, UUID.randomUUID(), event.aggregateId(), event.correlationId(), reason, event.termId(), closure,
                event.eventId(), event.type(), event.version());
    }

    public record Term(EnrollmentLifecycle lifecycle, String snapshotStatus) {}

    public record FrozenFee(UUID id, long unitPrice) {}

    public record Registration(UUID id, UUID student, UUID term, UUID section, UUID course, String code,
                               int credits, String status, long version) {
        public static Registration from(InboxEvent event) {
            JsonNode data = event.data();
            return new Registration(event.aggregateId(), UUID.fromString(data.required("studentId").asString()), event.termId(),
                    UUID.fromString(data.required("sectionId").asString()), UUID.fromString(data.required("courseId").asString()),
                    data.required("courseCode").asString(), data.required("credits").asInt(),
                    data.required("status").asString(), event.version());
        }

        public boolean sameResource(Registration other) {
            return student.equals(other.student) && term.equals(other.term) && section.equals(other.section)
                    && course.equals(other.course) && code.equals(other.code) && credits == other.credits;
        }
    }
}
