package vn.sdu.catalog.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.catalog.domain.CatalogRecords.Course;
import vn.sdu.catalog.domain.CatalogRecords.Section;
import vn.sdu.catalog.domain.CatalogRecords.Slot;

record SectionPublishedEvent(UUID id, String snapshotHash, String body, String bodyHash) {
    private static final DateTimeFormatter CLOCK_TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(JsonWriteFeature.ESCAPE_NON_ASCII, JsonWriteFeature.ESCAPE_FORWARD_SLASHES,
                    JsonWriteFeature.WRITE_HEX_UPPER_CASE)
            .build();

    static SectionPublishedEvent create(Section section, Course course, List<Slot> slots, long version,
                                        OffsetDateTime at, UUID correlationId) {
        // This event uses only ASCII property names, strings, null and safe integers.
        // Sorted maps and compact UTF-8 JSON therefore yield RFC 8785 bytes.
        var snapshot = new TreeMap<String, Object>();
        snapshot.put("sectionId", section.id().toString());
        snapshot.put("termId", section.termId().toString());
        snapshot.put("sectionCode", section.code());
        snapshot.put("courseId", course.id().toString());
        snapshot.put("courseCode", course.code());
        snapshot.put("courseName", course.name());
        snapshot.put("credits", section.credits());
        snapshot.put("capacity", section.capacity());
        snapshot.put("snapshotVersion", version);
        snapshot.put("scheduleSlots", slots.stream().map(slot -> new TreeMap<>(Map.of(
                "dayOfWeek", slot.dayOfWeek(),
                "startTime", slot.startTime().format(CLOCK_TIME),
                "endTime", slot.endTime().format(CLOCK_TIME)))).toList());
        String snapshotHash = sha256(JSON.writeValueAsString(snapshot));
        String timestamp = at.toInstant().toString();
        snapshot.put("snapshotHash", snapshotHash);
        snapshot.put("publishedAt", timestamp);

        var id = UUID.randomUUID();
        var envelope = new TreeMap<String, Object>();
        envelope.put("eventId", id.toString());
        envelope.put("eventType", "SectionPublished.v1");
        envelope.put("occurredAt", timestamp);
        envelope.put("correlationId", correlationId.toString());
        envelope.put("causationId", null);
        envelope.put("aggregateType", "Section");
        envelope.put("aggregateId", section.id().toString());
        envelope.put("aggregateVersion", version);
        envelope.put("producer", "catalog-service");
        envelope.put("data", snapshot);
        String body = JSON.writeValueAsString(envelope);
        return new SectionPublishedEvent(id, snapshotHash, body, sha256(body));
    }

    private static String sha256(String canonical) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }
}
