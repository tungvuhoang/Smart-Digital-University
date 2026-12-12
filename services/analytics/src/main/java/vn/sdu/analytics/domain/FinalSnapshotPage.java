package vn.sdu.analytics.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record FinalSnapshotPage(UUID termId, UUID closureId, long totalRegistrations,
                                List<Row> rows, String nextCursor) {
    public static final int MAX_SIZE = 100;
    private static final Set<String> PAGE_FIELDS = Set.of("termId", "closureId", "totalRegistrations", "items", "nextCursor");
    private static final Set<String> ROW_FIELDS = Set.of("registrationId", "studentId", "termId", "sectionId",
            "courseId", "courseCode", "credits");

    public static FinalSnapshotPage parse(JsonNode value) {
        requireFields(value, PAGE_FIELDS);
        var items = value.required("items");
        if (!items.isArray() || items.size() > MAX_SIZE) throw invalid();
        List<Row> rows = new ArrayList<>(items.size());
        for (var item : items) {
            requireFields(item, ROW_FIELDS);
            rows.add(new Row(uuid(item, "registrationId"), uuid(item, "studentId"), uuid(item, "termId"),
                    uuid(item, "sectionId"), uuid(item, "courseId"), text(item.required("courseCode"), 50),
                    integer(item.required("credits"), 1, 6)));
        }
        var cursor = value.required("nextCursor");
        return new FinalSnapshotPage(uuid(value, "termId"), uuid(value, "closureId"),
                count(value.required("totalRegistrations")), List.copyOf(rows),
                cursor.isNull() ? null : text(cursor, 500));
    }

    static void requireFields(JsonNode value, Set<String> names) {
        if (!value.isObject() || !Set.copyOf(value.propertyNames()).equals(names)) throw invalid();
    }

    private static int integer(JsonNode value, int lower, int upper) {
        if (!value.isNumber()) throw invalid();
        int result = value.decimalValue().intValueExact();
        if (result < lower || result > upper) throw invalid();
        return result;
    }

    static long count(JsonNode value) {
        if (!value.isNumber()) throw invalid();
        long result = value.decimalValue().longValueExact();
        if (result < 0 || result > 9_007_199_254_740_991L) throw invalid();
        return result;
    }

    static UUID uuid(JsonNode source, String field) {
        String value = text(source.required(field), 36);
        UUID id = UUID.fromString(value);
        if (!id.toString().equals(value)) throw invalid();
        return id;
    }

    private static String text(JsonNode value, int max) {
        if (!value.isString()) throw invalid();
        String result = value.asString();
        if (result.isEmpty() || result.codePointCount(0, result.length()) > max
                || result.codePoints().anyMatch(point -> point == 0 || point >= 0xd800 && point <= 0xdfff)) {
            throw invalid();
        }
        return result;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid Enrollment final snapshot page");
    }

    public record Row(UUID registrationId, UUID studentId, UUID termId, UUID sectionId,
                      UUID courseId, String courseCode, int credits) {}
}
