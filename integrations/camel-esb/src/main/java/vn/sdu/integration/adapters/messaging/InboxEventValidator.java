package vn.sdu.integration.adapters.messaging;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import vn.sdu.integration.application.IntegrationEvent;

import static vn.sdu.integration.domain.EventJson.JSON;
import static vn.sdu.integration.domain.EventJson.canonical;
import static vn.sdu.integration.domain.EventJson.hash;

final class InboxEventValidator {
    static final String QUEUE = "sdu.integration.events.v1";
    static final String DLQ = "sdu.integration.dlq.v1";
    static final String EXCHANGE = "sdu.domain.events.v1";
    private static final Map<String, Kind> KINDS = Map.of(
            "EnrollmentCreated.v1", new Kind("enrollment-created", "university.enrollment.created.v1",
                    "registrationId", "MOODLE", "ENROLLED", "ENROL"),
            "EnrollmentCancelled.v1", new Kind("enrollment-cancelled", "university.enrollment.cancelled.v1",
                    "registrationId", "MOODLE", "UNENROLLED", "UNENROL"),
            "PaymentRecorded.v1", new Kind("payment-recorded", "university.billing.payment-recorded.v1",
                    "invoiceId", "ACCOUNTING", "POSTED", "SUBMIT_PAYMENT"));

    private final Map<String, Predicate<JsonNode>> contracts;

    InboxEventValidator() throws IOException {
        var loaded = new HashMap<String, Predicate<JsonNode>>();
        for (var entry : KINDS.entrySet()) {
            try (var input = new ClassPathResource("event-schemas/" + entry.getValue().schema() + "-v1.json")
                    .getInputStream()) {
                loaded.put(entry.getKey(), InboxJsonContract.compile(JSON.readTree(input)));
            }
        }
        contracts = Map.copyOf(loaded);
    }

    IntegrationEvent read(Message delivery) {
        var headers = delivery.getMessageProperties();
        byte[] raw = delivery.getBody();
        UUID candidate = tryUuid(headers.getMessageId());
        if (raw.length == 0 || raw.length > 1_048_576) throw new Invalid(candidate, "INVALID_EVENT_SCHEMA");
        try {
            var event = JSON.readTree(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString());
            if (event == null || !event.isObject()) throw new Invalid(candidate, "INVALID_EVENT_SCHEMA");
            var id = tryUuid(event.path("eventId").asString(""));
            if (id != null) candidate = id;
            String type = event.path("eventType").asString("");
            var contract = contracts.get(type);
            if (contract == null) throw new Invalid(candidate, "UNSUPPORTED_EVENT");
            if (!contract.test(event)) throw new Invalid(candidate, "INVALID_EVENT_SCHEMA");
            var data = event.required("data");
            var kind = KINDS.get(type);
            UUID aggregateId = uuid(event, "aggregateId");
            UUID correlationId = uuid(event, "correlationId");
            UUID studentId = uuid(data, "studentId");
            long aggregateVersion = integer(event, "aggregateVersion");
            if (!aggregateId.equals(uuid(data, kind.aggregateField()))
                    || !validState(kind, data, aggregateVersion)
                    || !id.toString().equals(headers.getMessageId())
                    || !type.equals(headers.getType())
                    || !correlationId.toString().equals(headers.getCorrelationId())
                    || !kind.routingKey().equals(headers.getReceivedRoutingKey())
                    || !EXCHANGE.equals(headers.getReceivedExchange())
                    || !QUEUE.equals(headers.getConsumerQueue())
                    || !"application/json".equals(headers.getContentType())
                    || !"UTF-8".equalsIgnoreCase(headers.getContentEncoding())
                    || headers.getReceivedDeliveryMode() != MessageDeliveryMode.PERSISTENT) {
                throw new Invalid(candidate, "INVALID_EVENT_IDENTITY");
            }
            boolean accounting = kind.target().equals("ACCOUNTING");
            String key = accounting ? uuid(data, "paymentId").toString() : studentId + ":" + uuid(data, "sectionId");
            long version = accounting ? 1 : integer(data, "enrollmentPairVersion");
            byte[] canonicalData = JSON.writeValueAsBytes(canonical(data));
            return new IntegrationEvent(id, type, correlationId, event.required("aggregateType").asString(),
                    aggregateId, aggregateVersion, kind.routingKey(), studentId, uuid(data, "termId"),
                    kind.target(), key, version, kind.desiredState(), kind.operation(),
                    new String(canonicalData, StandardCharsets.UTF_8), hash(canonicalData),
                    hash(JSON.writeValueAsBytes(canonical(event))));
        } catch (JacksonException | CharacterCodingException | ArithmeticException | DateTimeParseException invalid) {
            throw new Invalid(candidate, "INVALID_EVENT_SCHEMA");
        }
    }

    private static boolean validState(Kind kind, JsonNode data, long aggregateVersion) {
        if (kind.target().equals("ACCOUNTING")) {
            return aggregateVersion == integer(data, "invoiceVersion")
                    && !time(data, "paidAt").isBefore(time(data, "issuedAt"));
        }
        return data.required("cancelledAt").isNull()
                || !time(data, "cancelledAt").isBefore(time(data, "registeredAt"));
    }

    private static Instant time(JsonNode node, String field) {
        return Instant.parse(node.required(field).asString());
    }

    private static UUID uuid(JsonNode node, String field) {
        return UUID.fromString(node.required(field).asString());
    }

    private static long integer(JsonNode node, String field) {
        return node.required(field).decimalValue().longValueExact();
    }

    static UUID tryUuid(String raw) {
        if (raw == null) return null;
        try {
            var value = UUID.fromString(raw);
            return value.toString().equals(raw) ? value : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private record Kind(String schema, String routingKey, String aggregateField,
                        String target, String desiredState, String operation) {}

    static final class Invalid extends RuntimeException {
        final UUID id;

        Invalid(UUID id, String reason) {
            super(reason);
            this.id = id;
        }
    }
}
