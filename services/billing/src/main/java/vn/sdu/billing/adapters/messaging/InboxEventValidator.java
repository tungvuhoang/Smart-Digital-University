package vn.sdu.billing.adapters.messaging;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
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

public final class InboxEventValidator {
    public static final String QUEUE = "sdu.billing.events.v1";
    private static final Map<String, Kind> KINDS = Map.of(
            "TermRegistrationOpened.v1", new Kind("term-registration-opened", "term-opened", "termId"),
            "TermRegistrationClosed.v1", new Kind("term-registration-closed", "term-closed", "termId"),
            "EnrollmentCreated.v1", new Kind("enrollment-created", "created", "registrationId"),
            "EnrollmentCancelled.v1", new Kind("enrollment-cancelled", "cancelled", "registrationId"));
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonWriteFeature.ESCAPE_NON_ASCII, JsonWriteFeature.ESCAPE_FORWARD_SLASHES,
                    JsonWriteFeature.WRITE_HEX_UPPER_CASE).build();

    private final Map<String, Predicate<JsonNode>> contracts;

    public InboxEventValidator() throws IOException {
        var loaded = new HashMap<String, Predicate<JsonNode>>();
        for (var entry : KINDS.entrySet()) {
            try (var schema = new ClassPathResource("event-schemas/" + entry.getValue().schema() + "-v1.json")
                    .getInputStream()) {
                loaded.put(entry.getKey(), InboxJsonContract.compile(JSON.readTree(schema)));
            }
        }
        contracts = Map.copyOf(loaded);
    }

    public InboxEvent read(Message delivery) {
        var properties = delivery.getMessageProperties();
        byte[] body = delivery.getBody();
        UUID candidate = tryUuid(properties.getMessageId());
        if (body.length == 0 || body.length > 1_048_576) reject(candidate, "INVALID_EVENT_SCHEMA");
        try {
            var decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body));
            JsonNode event = JSON.readTree(decoded.toString());
            if (event == null || !event.isObject()) reject(candidate, "INVALID_EVENT_SCHEMA");
            UUID id = tryUuid(event.path("eventId").asString(""));
            String type = event.path("eventType").asString("");
            var contract = contracts.get(type);
            if (contract == null) reject(id == null ? candidate : id, "UNSUPPORTED_EVENT");
            if (!contract.test(event)) reject(id == null ? candidate : id, "INVALID_EVENT_SCHEMA");
            var kind = KINDS.get(type);
            JsonNode data = event.required("data");
            UUID aggregate = UUID.fromString(event.required("aggregateId").asString());
            UUID term = UUID.fromString(data.required("termId").asString());
            UUID correlation = UUID.fromString(event.required("correlationId").asString());
            long version = event.required("aggregateVersion").decimalValue().longValueExact();
            if (!aggregate.toString().equals(data.required(kind.identity()).asString())
                    || !validState(kind, data, version)
                    || !id.equals(candidate) || !type.equals(properties.getType())
                    || !correlation.toString().equals(properties.getCorrelationId())
                    || !("university.enrollment." + kind.route() + ".v1").equals(properties.getReceivedRoutingKey())
                    || !QUEUE.equals(properties.getConsumerQueue())
                    || !"application/json".equals(properties.getContentType())
                    || !"UTF-8".equalsIgnoreCase(properties.getContentEncoding())) {
                reject(id, "INVALID_EVENT_IDENTITY");
            }
            JsonNode normalized = canonical(data);
            return new InboxEvent(id, type, event.required("producer").asString(),
                    event.required("aggregateType").asString(), aggregate, term, version, correlation, normalized,
                    hash(JSON.writeValueAsBytes(normalized)), canonicalHash(event));
        } catch (JacksonException | CharacterCodingException | ArithmeticException invalid) {
            throw new Invalid(candidate, "INVALID_EVENT_SCHEMA");
        }
    }

    private static boolean validState(Kind kind, JsonNode data, long version) {
        if (kind.identity().equals("registrationId")) {
            var cancelled = data.required("cancelledAt");
            return cancelled.isNull() || !Instant.parse(cancelled.asString()).isBefore(time(data, "registeredAt"));
        }
        Instant open = time(data, "registrationOpenAt");
        Instant close = time(data, "registrationCloseAt");
        var opened = data.required("openedAt");
        var closed = data.required("closedAt");
        return version == data.required("termVersion").decimalValue().longValueExact()
                && open.isBefore(close) && close.isBefore(time(data, "paymentDueAt"))
                && (opened.isNull() || (!Instant.parse(opened.asString()).isBefore(open)
                        && Instant.parse(opened.asString()).isBefore(close)))
                && (closed.isNull() || !Instant.parse(closed.asString()).isBefore(close));
    }

    private static Instant time(JsonNode data, String key) {
        return Instant.parse(data.required(key).asString());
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
        // Each numeric field in these contracts is a safe JSON integer.
        return value.isNumber() ? JSON.getNodeFactory().numberNode(value.decimalValue().longValueExact()) : value;
    }

    static String hash(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    static String canonicalHash(JsonNode value) {
        return hash(JSON.writeValueAsBytes(canonical(value)));
    }

    private static UUID tryUuid(String raw) {
        if (raw == null) return null;
        try {
            var value = UUID.fromString(raw);
            return value.toString().equals(raw) ? value : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static void reject(UUID id, String reason) {
        throw new Invalid(id, reason);
    }

    record Kind(String schema, String route, String identity) {}

    static final class Invalid extends RuntimeException {
        final UUID id;

        Invalid(UUID id, String reason) {
            super(reason);
            this.id = id;
        }
    }
}
