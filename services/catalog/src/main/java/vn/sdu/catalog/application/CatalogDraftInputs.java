package vn.sdu.catalog.application;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.catalog.domain.CatalogRecords.Slot;

final class CatalogDraftInputs {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Pattern TIMESTAMP = Pattern.compile(
            "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,6})?Z");
    private static final Set<String> TERM_CREATE = Set.of(
            "code", "name", "registrationOpenAt", "registrationCloseAt", "paymentDueAt");
    private static final Set<String> TERM_PATCH = Set.of(
            "name", "registrationOpenAt", "registrationCloseAt", "paymentDueAt");
    private static final Set<String> COURSE = Set.of("code", "name", "defaultCredits");
    private static final Set<String> SECTION_CREATE = Set.of(
            "termId", "courseId", "sectionCode", "credits", "capacity", "scheduleSlots");
    private static final Set<String> SECTION_PATCH = Set.of(
            "courseId", "sectionCode", "credits", "capacity", "scheduleSlots");
    private static final Set<String> SLOT = Set.of("dayOfWeek", "startTime", "endTime");
    private static final Pattern WEEKLY_TIME = Pattern.compile("(?:[01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]");

    private CatalogDraftInputs() {}

    static TermInput term(byte[] raw, boolean create) {
        var body = object(raw, create ? TERM_CREATE : TERM_PATCH, create);
        return new TermInput(text(body, "code", 50), text(body, "name", 200),
                timestamp(body, "registrationOpenAt"), timestamp(body, "registrationCloseAt"),
                timestamp(body, "paymentDueAt"));
    }

    static CourseInput course(byte[] raw, boolean create) {
        var body = object(raw, COURSE, create);
        return new CourseInput(text(body, "code", 50), text(body, "name", 200),
                boundedInteger(body, "defaultCredits", 1, 6));
    }

    static SectionInput section(byte[] raw, boolean create) {
        var body = object(raw, create ? SECTION_CREATE : SECTION_PATCH, create);
        return new SectionInput(uuid(body, "termId"), uuid(body, "courseId"), text(body, "sectionCode", 50),
                boundedInteger(body, "credits", 1, 6), boundedInteger(body, "capacity", 1, 1000),
                slots(body.get("scheduleSlots")));
    }

    static void publication(byte[] raw) {
        var body = decode(raw);
        if (!body.isObject() || !body.isEmpty()) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
    }

    private static JsonNode decode(byte[] raw) {
        if (raw == null) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
        try {
            var decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw));
            var body = JSON.readTree(decoded.toString());
            if (body == null) {
                throw CatalogFailure.INVALID_REQUEST.rejection();
            }
            return body;
        } catch (JacksonException | CharacterCodingException malformed) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
    }

    private static JsonNode object(byte[] raw, Set<String> allowed, boolean allRequired) {
        var body = decode(raw);
        if (!body.isObject() || body.isEmpty() || !allowed.containsAll(body.propertyNames())
                || (allRequired && body.size() != allowed.size())) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
        return body;
    }

    private static String text(JsonNode body, String field, int maxLength) {
        var node = body.get(field);
        if (node == null) {
            return null;
        }
        if (!node.isString()) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
        var value = node.asString();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > maxLength || value.indexOf(0) >= 0) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
        return value;
    }

    private static OffsetDateTime timestamp(JsonNode body, String field) {
        var value = text(body, field, 27);
        if (value == null) {
            return null;
        }
        if (!TIMESTAMP.matcher(value).matches()) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException malformed) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
    }

    private static Integer boundedInteger(JsonNode body, String field, int min, int max) {
        var node = body.get(field);
        if (node == null) {
            return null;
        }
        if (!node.isNumber()) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
        var value = node.decimalValue();
        if (value.stripTrailingZeros().scale() > 0) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
        if (value.compareTo(BigDecimal.valueOf(min)) < 0 || value.compareTo(BigDecimal.valueOf(max)) > 0) {
            throw CatalogFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        }
        return value.intValueExact();
    }

    private static UUID uuid(JsonNode body, String field) {
        String raw = text(body, field, 36);
        if (raw == null) {
            return null;
        }
        try {
            var id = UUID.fromString(raw);
            if (id.toString().equals(raw)) {
                return id;
            }
        } catch (IllegalArgumentException malformed) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
        throw CatalogFailure.INVALID_REQUEST.rejection();
    }

    private static List<Slot> slots(JsonNode node) {
        if (node == null) {
            return null;
        }
        if (!node.isArray()) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
        var slots = new ArrayList<Slot>(node.size());
        for (var value : node) {
            if (!value.isObject() || !SLOT.equals(Set.copyOf(value.propertyNames()))) {
                throw CatalogFailure.INVALID_REQUEST.rejection();
            }
            int day = boundedInteger(value, "dayOfWeek", 1, 7);
            var start = weeklyTime(value, "startTime");
            var end = weeklyTime(value, "endTime");
            slots.add(new Slot(UUID.randomUUID(), day, start, end));
        }
        slots.sort(Comparator.comparingInt(Slot::dayOfWeek).thenComparing(Slot::startTime).thenComparing(Slot::endTime));
        validateSortedSlots(slots);
        return List.copyOf(slots);
    }

    static void validateSortedSlots(List<Slot> slots) {
        if (slots.isEmpty()) {
            throw CatalogFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        }
        for (var slot : slots) {
            if (slot.dayOfWeek() < 1 || slot.dayOfWeek() > 7 || !slot.startTime().isBefore(slot.endTime())
                    || slot.startTime().getNano() != 0 || slot.endTime().getNano() != 0) {
                throw CatalogFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
            }
        }
        for (int index = 1; index < slots.size(); index++) {
            var previous = slots.get(index - 1);
            var next = slots.get(index);
            if (previous.dayOfWeek() == next.dayOfWeek() && next.startTime().isBefore(previous.endTime())) {
                throw CatalogFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
            }
        }
    }

    private static LocalTime weeklyTime(JsonNode slot, String field) {
        var value = text(slot, field, 8);
        if (!WEEKLY_TIME.matcher(value).matches()) {
            throw CatalogFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        }
        return LocalTime.parse(value);
    }

    record TermInput(String code, String name, OffsetDateTime openAt, OffsetDateTime closeAt,
                     OffsetDateTime paymentDueAt) {}

    record CourseInput(String code, String name, Integer defaultCredits) {}

    record SectionInput(UUID termId, UUID courseId, String code, Integer credits, Integer capacity, List<Slot> slots) {}
}
