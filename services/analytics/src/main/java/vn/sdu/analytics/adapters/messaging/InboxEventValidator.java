package vn.sdu.analytics.adapters.messaging;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.amqp.core.Message;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

final class InboxEventValidator {
    static final String QUEUE = "sdu.analytics.events.v1";
    private static final Map<String, Kind> KINDS = Map.of(
            "StudentStatusChanged.v1", new Kind("student-status-changed", "student.status-changed", "studentId", "statusVersion"),
            "SectionPublished.v1", new Kind("section-published", "catalog.section-published", "sectionId", "snapshotVersion"),
            "TermRegistrationOpened.v1", new Kind("term-registration-opened", "enrollment.term-opened", "termId", "termVersion"),
            "TermRegistrationClosed.v1", new Kind("term-registration-closed", "enrollment.term-closed", "termId", "termVersion"),
            "EnrollmentCreated.v1", new Kind("enrollment-created", "enrollment.created", "registrationId", null),
            "EnrollmentCancelled.v1", new Kind("enrollment-cancelled", "enrollment.cancelled", "registrationId", null),
            "InvoiceIssued.v1", new Kind("invoice-issued", "billing.invoice-issued", "invoiceId", null),
            "PaymentRecorded.v1", new Kind("payment-recorded", "billing.payment-recorded", "invoiceId", "invoiceVersion"),
            "IntegrationStatusChanged.v1", new Kind("integration-status-changed", "integration.status-changed", null, "statusVersion"));
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonWriteFeature.ESCAPE_NON_ASCII, JsonWriteFeature.ESCAPE_FORWARD_SLASHES,
                    JsonWriteFeature.WRITE_HEX_UPPER_CASE).build();
    private static final Comparator<JsonNode> SLOT_ORDER = Comparator
            .comparingInt((JsonNode slot) -> slot.required("dayOfWeek").asInt())
            .thenComparing(slot -> slot.required("startTime").asString())
            .thenComparing(slot -> slot.required("endTime").asString());

    private final Predicate<JsonNode> envelope;
    private final Map<String, Predicate<JsonNode>> contracts;

    InboxEventValidator() throws IOException {
        envelope = schema("event-envelope");
        var loaded = new HashMap<String, Predicate<JsonNode>>();
        for (var entry : KINDS.entrySet()) {
            loaded.put(entry.getKey(), schema(entry.getValue().schema()));
        }
        contracts = Map.copyOf(loaded);
    }

    private static Predicate<JsonNode> schema(String filename) throws IOException {
        try (var input = new ClassPathResource("event-schemas/" + filename + "-v1.json").getInputStream()) {
            return InboxJsonContract.compile(JSON.readTree(input));
        }
    }

    InboxEvent read(Message delivery) {
        var properties = delivery.getMessageProperties();
        UUID candidate = tryUuid(properties.getMessageId());
        try {
            var decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(delivery.getBody()));
            JsonNode event = JSON.readTree(decoded.toString());
            if (event == null || !event.isObject()) {
                throw new Invalid(candidate, "INVALID_EVENT_SCHEMA");
            }
            UUID id = tryUuid(event.path("eventId").asString(""));
            if (id != null) {
                candidate = id;
            }
            String type = event.path("eventType").asString("");
            var contract = contracts.get(type);
            if (contract == null) {
                throw new Invalid(candidate, "UNSUPPORTED_EVENT");
            }
            if (!envelope.test(event) || !contract.test(event)) {
                throw new Invalid(candidate, "INVALID_EVENT_SCHEMA");
            }
            var kind = KINDS.get(type);
            JsonNode data = canonical(event.required("data"));
            UUID aggregate = UUID.fromString(event.required("aggregateId").asString());
            long version = event.required("aggregateVersion").decimalValue().longValueExact();
            if ((kind.identity() != null && !aggregate.toString().equals(data.required(kind.identity()).asString()))
                    || (kind.version() != null && version != data.required(kind.version()).asLong())
                    || !id.toString().equals(properties.getMessageId())
                    || !type.equals(properties.getType())
                    || !event.required("correlationId").asString().equals(properties.getCorrelationId())
                    || !("university." + kind.route() + ".v1").equals(properties.getReceivedRoutingKey())
                    || !QUEUE.equals(properties.getConsumerQueue())
                    || !"application/json".equals(properties.getContentType())
                    || !"UTF-8".equalsIgnoreCase(properties.getContentEncoding())) {
                throw new Invalid(id, "INVALID_EVENT_IDENTITY");
            }
            if (!validSemantics(type, data)) {
                throw new Invalid(id, "INVALID_EVENT_DATA");
            }
            return new InboxEvent(id, type, event.required("aggregateType").asString(), aggregate, version,
                    event.required("occurredAt").asString(), data, canonicalHash(data), canonicalHash(event));
        } catch (JacksonException | CharacterCodingException | ArithmeticException invalid) {
            throw new Invalid(candidate, "INVALID_EVENT_SCHEMA");
        }
    }

    private static boolean validSemantics(String type, JsonNode data) {
        return switch (type) {
            case "SectionPublished.v1" -> validSection(data);
            case "TermRegistrationOpened.v1", "TermRegistrationClosed.v1" -> validLifecycle(data);
            case "EnrollmentCreated.v1" -> !data.required("courseCode").asString().contains("\u0000");
            case "EnrollmentCancelled.v1" -> !data.required("courseCode").asString().contains("\u0000")
                    && !instant(data, "cancelledAt").isBefore(instant(data, "registeredAt"));
            case "PaymentRecorded.v1" -> !instant(data, "paidAt").isBefore(instant(data, "issuedAt"));
            case "IntegrationStatusChanged.v1" -> validTarget(data);
            default -> true;
        };
    }

    private static boolean validLifecycle(JsonNode data) {
        var open = instant(data, "registrationOpenAt");
        var close = instant(data, "registrationCloseAt");
        if (!open.isBefore(close) || !close.isBefore(instant(data, "paymentDueAt"))) {
            return false;
        }
        if (!data.required("openedAt").isNull()) {
            var opened = instant(data, "openedAt");
            if (opened.isBefore(open) || !opened.isBefore(close)) {
                return false;
            }
        }
        return data.required("closedAt").isNull() || !instant(data, "closedAt").isBefore(close);
    }

    private static boolean validSection(JsonNode data) {
        var slots = data.required("scheduleSlots").valueStream().sorted(SLOT_ORDER).toList();
        var snapshot = (ObjectNode) data.deepCopy();
        snapshot.remove(List.of("publishedAt", "snapshotHash"));
        var sorted = snapshot.putArray("scheduleSlots");
        slots.forEach(sorted::add);
        if (!canonicalHash(snapshot).equals(data.required("snapshotHash").asString())
                || List.of("sectionCode", "courseCode", "courseName").stream()
                .anyMatch(field -> data.required(field).asString().contains("\u0000"))) {
            return false;
        }
        int previousDay = 0;
        String previousEnd = "";
        for (var slot : slots) {
            int day = slot.required("dayOfWeek").asInt();
            String start = slot.required("startTime").asString();
            String end = slot.required("endTime").asString();
            if (start.compareTo(end) >= 0 || (day == previousDay && start.compareTo(previousEnd) < 0)) {
                return false;
            }
            previousDay = day;
            previousEnd = end;
        }
        return true;
    }

    private static boolean validTarget(JsonNode data) {
        String key = data.required("resourceKey").asString();
        if (data.required("target").asString().equals("ACCOUNTING")) {
            return tryUuid(key) != null;
        }
        String[] parts = key.split(":", -1);
        return parts.length == 2 && tryUuid(parts[0]) != null && tryUuid(parts[1]) != null
                && parts[0].equals(data.required("studentId").asString(""));
    }

    private static Instant instant(JsonNode data, String field) {
        return java.time.OffsetDateTime.parse(data.required(field).asString()).toInstant();
    }

    static JsonNode canonical(JsonNode value) {
        if (value.isObject()) {
            var object = JSON.createObjectNode();
            value.propertyNames().stream().sorted().forEach(field -> object.set(field, canonical(value.get(field))));
            return object;
        }
        if (value.isArray()) {
            var array = JSON.createArrayNode();
            value.forEach(element -> array.add(canonical(element)));
            return array;
        }
        return value.isNumber() ? JSON.getNodeFactory().numberNode(value.decimalValue().longValueExact()) : value;
    }

    static String hash(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    private static String canonicalHash(JsonNode value) {
        return hash(canonicalBytes(value));
    }

    static byte[] canonicalBytes(JsonNode value) {
        return JSON.writeValueAsBytes(canonical(value));
    }

    private static UUID tryUuid(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            var id = UUID.fromString(raw);
            return id.toString().equals(raw) ? id : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private record Kind(String schema, String route, String identity, String version) {}

    static final class Invalid extends RuntimeException {
        final UUID id;

        Invalid(UUID id, String reason) {
            super(reason);
            this.id = id;
        }
    }
}
