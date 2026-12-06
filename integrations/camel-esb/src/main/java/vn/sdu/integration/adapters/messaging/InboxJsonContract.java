package vn.sdu.integration.adapters.messaging;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import vn.sdu.integration.domain.EventJson;

// The keywords used by the packaged Integration inbox contracts. A schema change fails startup until supported.
final class InboxJsonContract {
    private static final Set<String> KEYWORDS = Set.of("$schema", "type", "const", "enum", "properties", "required",
            "additionalProperties", "items", "minItems", "maxItems", "uniqueItems", "format", "pattern",
            "minLength", "maxLength", "minimum", "maximum", "anyOf");
    private static final BigDecimal MAX_INTEGER = BigDecimal.valueOf(9_007_199_254_740_991L);

    private InboxJsonContract() {}

    static Predicate<JsonNode> compile(JsonNode schema) {
        if (!schema.isObject() || !KEYWORDS.containsAll(schema.propertyNames())) {
            throw new IllegalArgumentException("Unsupported keyword in inbox event schema");
        }
        var branches = schema.path("anyOf").valueStream().map(InboxJsonContract::compile).toList();
        var properties = new java.util.HashMap<String, Predicate<JsonNode>>();
        for (var field : schema.path("properties").properties()) {
            properties.put(field.getKey(), compile(field.getValue()));
        }
        var required = schema.path("required").valueStream().map(JsonNode::asString).toList();
        Predicate<JsonNode> item = schema.has("items") ? compile(schema.required("items")) : unused -> true;
        Pattern pattern = schema.has("pattern") ? Pattern.compile(schema.required("pattern").asString()) : null;
        String type = schema.path("type").asString("");
        String format = schema.path("format").asString("");
        if (!Set.of("", "object", "array", "string", "integer", "null").contains(type)
                || !Set.of("", "uuid", "date-time").contains(format)) {
            throw new IllegalArgumentException("Unsupported type or format in inbox event schema");
        }
        return value -> {
            if (schema.has("const") && !equal(schema.required("const"), value)) return false;
            if (schema.has("enum") && schema.required("enum").valueStream().noneMatch(option -> equal(option, value))) {
                return false;
            }
            if (!branches.isEmpty() && branches.stream().noneMatch(option -> option.test(value))) return false;
            return switch (type) {
                case "object" -> value.isObject()
                        && value.propertyNames().containsAll(required)
                        && (schema.path("additionalProperties").asBoolean(true)
                            || properties.keySet().containsAll(value.propertyNames()))
                        && properties.entrySet().stream().allMatch(field ->
                                !value.has(field.getKey()) || field.getValue().test(value.get(field.getKey())));
                case "array" -> array(schema, value, item);
                case "string" -> text(schema, value, pattern, format);
                case "integer" -> integer(schema, value);
                case "null" -> value.isNull();
                default -> true;
            };
        };
    }

    private static boolean equal(JsonNode first, JsonNode second) {
        if (first.isNumber() && second.isNumber()) {
            return first.decimalValue().compareTo(second.decimalValue()) == 0;
        }
        return first.equals(second);
    }

    private static boolean integer(JsonNode schema, JsonNode value) {
        if (!value.isNumber()) return false;
        BigDecimal number = value.decimalValue();
        return number.abs().compareTo(MAX_INTEGER) <= 0
                && (number.scale() <= 0 || number.stripTrailingZeros().scale() <= 0)
                && (!schema.has("minimum") || number.compareTo(schema.required("minimum").decimalValue()) >= 0)
                && (!schema.has("maximum") || number.compareTo(schema.required("maximum").decimalValue()) <= 0);
    }

    private static boolean array(JsonNode schema, JsonNode value, Predicate<JsonNode> item) {
        if (!value.isArray() || value.size() < schema.path("minItems").asInt(0)
                || value.size() > schema.path("maxItems").asInt(Integer.MAX_VALUE)) return false;
        if (!value.valueStream().allMatch(item)) return false;
        if (!schema.path("uniqueItems").asBoolean()) return true;
        Set<JsonNode> distinct = new HashSet<>();
        return value.valueStream().map(EventJson::canonical).allMatch(distinct::add);
    }

    private static boolean text(JsonNode schema, JsonNode value, Pattern pattern, String format) {
        if (!value.isString()) return false;
        String string = value.asString();
        int length = string.codePointCount(0, string.length());
        if (length < schema.path("minLength").asInt(0) || length > schema.path("maxLength").asInt(Integer.MAX_VALUE)
                || string.codePoints().anyMatch(code -> code >= 0xd800 && code <= 0xdfff)
                || (pattern != null && !pattern.matcher(string).matches())) return false;
        try {
            return switch (format) {
                case "uuid" -> java.util.UUID.fromString(string).toString().equals(string);
                case "date-time" -> OffsetDateTime.parse(string) != null;
                default -> true;
            };
        } catch (DateTimeParseException | IllegalArgumentException invalid) {
            return false;
        }
    }
}
