package vn.sdu.enrollment.adapters.messaging;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.jdbc.core.JdbcOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

final class SectionPublishedHandler implements InboxHandler {
    private static final String IMMUTABLE_CONFLICT = "IMMUTABLE_SNAPSHOT_CONFLICT";
    private static final Comparator<JsonNode> SLOT_ORDER = Comparator
            .comparingInt((JsonNode slot) -> slot.required("dayOfWeek").asInt())
            .thenComparing(slot -> slot.required("startTime").asString())
            .thenComparing(slot -> slot.required("endTime").asString());

    private final JdbcOperations jdbc;
    private final TermReadiness readiness;

    SectionPublishedHandler(JdbcOperations jdbc) {
        this.jdbc = jdbc;
        readiness = new TermReadiness(jdbc);
    }

    @Override
    public void apply(InboxEvent event) {
        prepare(event).run();
    }

    @Override
    public Runnable prepare(InboxEvent event) {
        var slots = validatedSlots(event.data());
        var data = event.data();
        var section = event.aggregateId();
        String hash = data.required("snapshotHash").asString();
        readiness.checkManifestSection(event, hash);
        var publishedAt = OffsetDateTime.parse(data.required("publishedAt").asString());
        var existing = jdbc.queryForList("""
                SELECT term_id=? AND snapshot_version=? AND snapshot_hash=? AND published_at=?
                FROM catalog_projection WHERE section_id=?
                """, Boolean.class, event.termId(), event.version(), hash, publishedAt, section);
        if (!existing.isEmpty()) {
            if (!existing.getFirst()) throw new Rejected(IMMUTABLE_CONFLICT);
            return () -> readiness.evaluate(event);
        }
        return () -> insertProjection(event, slots, hash, publishedAt);
    }

    private void insertProjection(InboxEvent event, List<JsonNode> slots, String hash, OffsetDateTime publishedAt) {
        var data = event.data();
        var section = event.aggregateId();
        int capacity = data.required("capacity").asInt();
        jdbc.update("""
                INSERT INTO catalog_projection (section_id,term_id,course_id,section_code,course_code,course_name,
                    credits,capacity,snapshot_version,snapshot_hash,published_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, section, event.termId(), UUID.fromString(data.required("courseId").asString()),
                data.required("sectionCode").asString(), data.required("courseCode").asString(),
                data.required("courseName").asString(), data.required("credits").asInt(), capacity,
                event.version(), hash, publishedAt);
        for (int index = 0; index < slots.size(); index++) {
            var slot = slots.get(index);
            jdbc.update("""
                    INSERT INTO catalog_schedule_projection (section_id,slot_index,day_of_week,start_time,end_time)
                    VALUES (?,?,?,?,?)
                    """, section, index, slot.required("dayOfWeek").asInt(),
                    LocalTime.parse(slot.required("startTime").asString()),
                    LocalTime.parse(slot.required("endTime").asString()));
        }
        jdbc.update("INSERT INTO seat_ledger (section_id,capacity,used_seats) VALUES (?,?,0)", section, capacity);
        readiness.evaluate(event);
    }

    @Override
    public void validateIgnored(InboxEvent event) {
        validatedSlots(event.data());
    }

    @Override
    public void recordRejection(InboxEvent event, String reason) {
        recordRejection(event, reason, false);
    }

    @Override
    public void recordRejectionUnderTermLock(InboxEvent event, String reason) {
        recordRejection(event, reason, true);
    }

    private void recordRejection(InboxEvent event, String reason, boolean termLocked) {
        if (!IMMUTABLE_CONFLICT.equals(reason) && !"AGGREGATE_VERSION_CONFLICT".equals(reason)
                && !"EVENT_ID_CONFLICT".equals(reason) && !TermReadiness.UNEXPECTED_SECTION.equals(reason)
                && !TermReadiness.SECTION_MISMATCH.equals(reason)) return;

        var projectedTerms = jdbc.queryForList("SELECT term_id FROM catalog_projection WHERE section_id=?",
                UUID.class, event.aggregateId());
        var terms = Stream.concat(Stream.of(event.termId()), projectedTerms.stream()).distinct().sorted().toList();
        // A cross-term conflict must restart quarantine to acquire both term locks in the same order.
        if (termLocked && terms.size() > 1) throw new Rejected(reason);
        if (!termLocked) terms.forEach(term -> InboxProcessor.lockTerm(jdbc, term));
        for (UUID term : terms) {
            jdbc.update("""
                    INSERT INTO integrity_blocks (block_id,term_id,scope,resource_id,reason,evidence)
                    VALUES (?,?,'SECTION',?,?,jsonb_build_object('eventId',CAST(? AS uuid),
                        'payloadHash',CAST(? AS text),'aggregateVersion',CAST(? AS bigint)))
                    ON CONFLICT (term_id,scope,resource_id) WHERE resolved_at IS NULL DO NOTHING
                    """, UUID.randomUUID(), term, event.aggregateId(), reason, event.eventId(), event.envelopeHash(),
                    event.version());
        }
    }

    private static List<JsonNode> validatedSlots(JsonNode data) {
        var slots = data.required("scheduleSlots").valueStream().sorted(SLOT_ORDER).toList();
        var snapshot = (ObjectNode) data.deepCopy();
        snapshot.remove(List.of("publishedAt", "snapshotHash"));
        var sortedSlots = snapshot.putArray("scheduleSlots");
        slots.forEach(sortedSlots::add);
        if (!InboxEventValidator.canonicalHash(snapshot).equals(data.required("snapshotHash").asString())) {
            throw new Rejected("SNAPSHOT_HASH_MISMATCH");
        }

        int previousDay = 0;
        String previousEnd = "";
        for (var slot : slots) {
            int day = slot.required("dayOfWeek").asInt();
            String start = slot.required("startTime").asString();
            String end = slot.required("endTime").asString();
            if (start.compareTo(end) >= 0 || (day == previousDay && start.compareTo(previousEnd) < 0)) {
                throw new Rejected("INVALID_SECTION_SCHEDULE");
            }
            previousDay = day;
            previousEnd = end;
        }
        if (Stream.of("sectionCode", "courseCode", "courseName").anyMatch(field -> data.required(field).asString().contains("\0"))) {
            throw new Rejected("INVALID_SECTION_SNAPSHOT");
        }
        return slots;
    }
}
