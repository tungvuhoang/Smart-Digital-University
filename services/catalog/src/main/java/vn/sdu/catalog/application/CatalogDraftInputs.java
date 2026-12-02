package vn.sdu.catalog.application;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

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

    private CatalogDraftInputs() {}

    static TermInput term(byte[] raw, boolean create) {
        var body = object(raw, create ? TERM_CREATE : TERM_PATCH, create);
        return new TermInput(text(body, "code", 50), text(body, "name", 200),
                timestamp(body, "registrationOpenAt"), timestamp(body, "registrationCloseAt"),
                timestamp(body, "paymentDueAt"));
    }

    static CourseInput course(byte[] raw, boolean create) {
        var body = object(raw, COURSE, create);
        return new CourseInput(text(body, "code", 50), text(body, "name", 200), credits(body));
    }

    private static JsonNode object(byte[] raw, Set<String> allowed, boolean allRequired) {
        try {
            if (raw == null) {
                throw CatalogFailure.INVALID_REQUEST.rejection();
            }
            var decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw));
            var body = JSON.readTree(decoded.toString());
            if (body == null || !body.isObject() || body.isEmpty() || !allowed.containsAll(body.propertyNames())
                    || (allRequired && body.size() != allowed.size())) {
                throw CatalogFailure.INVALID_REQUEST.rejection();
            }
            return body;
        } catch (JacksonException | CharacterCodingException malformed) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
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

    private static Integer credits(JsonNode body) {
        var node = body.get("defaultCredits");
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
        if (value.compareTo(BigDecimal.ONE) < 0 || value.compareTo(BigDecimal.valueOf(6)) > 0) {
            throw CatalogFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        }
        return value.intValueExact();
    }

    record TermInput(String code, String name, OffsetDateTime openAt, OffsetDateTime closeAt,
                     OffsetDateTime paymentDueAt) {}

    record CourseInput(String code, String name, Integer defaultCredits) {}
}
