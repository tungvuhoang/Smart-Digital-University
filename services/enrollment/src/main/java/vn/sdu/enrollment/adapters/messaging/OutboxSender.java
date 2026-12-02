package vn.sdu.enrollment.adapters.messaging;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.enrollment.adapters.messaging.OutboxStore.Claim;

public final class OutboxSender {
    public static final String EXCHANGE = "sdu.domain.events.v1";
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(JsonWriteFeature.ESCAPE_NON_ASCII, JsonWriteFeature.ESCAPE_FORWARD_SLASHES,
                    JsonWriteFeature.WRITE_HEX_UPPER_CASE).build();
    private final RabbitTemplate rabbit;
    private final Duration timeout;

    public OutboxSender(RabbitTemplate rabbit, Duration timeout) {
        this.rabbit = rabbit;
        this.timeout = timeout;
    }

    public Map<UUID, String> send(List<Claim> claims) {
        var results = new HashMap<UUID, String>();
        var inFlight = new ArrayList<Pending>();
        boolean disconnected = false;
        for (var claim : claims) {
            if (disconnected) {
                results.put(claim.eventId(), "PUBLISH_DEFERRED");
                continue;
            }
            var properties = new MessageProperties();
            properties.setMessageId(claim.eventId().toString());
            properties.setCorrelationId(claim.correlationId().toString());
            properties.setType(claim.eventType());
            properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
            properties.setContentEncoding(StandardCharsets.UTF_8.name());
            properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
            byte[] body = JSON.writeValueAsBytes(canonical(JSON.readTree(claim.payload())));
            if (body.length > 1_048_576) {
                results.put(claim.eventId(), "EVENT_TOO_LARGE");
                continue;
            }
            var result = new CorrelationData(claim.eventId() + ":" + claim.token());
            try {
                rabbit.send(EXCHANGE, claim.routingKey(), new Message(body, properties), result);
                result.getFuture().orTimeout(timeout.toNanos(), TimeUnit.NANOSECONDS);
                inFlight.add(new Pending(claim.eventId(), result));
            } catch (AmqpException failure) {
                results.put(claim.eventId(), "BROKER_UNAVAILABLE");
                disconnected = true;
            }
        }
        for (var pending : inFlight) {
            results.put(pending.id(), result(pending));
        }
        return results;
    }

    private static JsonNode canonical(JsonNode value) {
        // Domain contracts use integral JSON numbers. JSONB has already normalized the stored syntax.
        if (value.isObject()) {
            var sorted = JSON.createObjectNode();
            value.propertyNames().stream().sorted().forEach(field -> sorted.set(field, canonical(value.get(field))));
            return sorted;
        }
        if (value.isArray()) {
            var array = JSON.createArrayNode();
            value.forEach(element -> array.add(canonical(element)));
            return array;
        }
        return value;
    }

    private static String result(Pending pending) {
        try {
            var confirm = pending.data().getFuture().get();
            if (pending.data().getReturned() != null) {
                return "MANDATORY_RETURN";
            }
            return confirm.isAck() ? null : "NEGATIVE_CONFIRM";
        } catch (ExecutionException failure) {
            return failure.getCause() instanceof TimeoutException ? "CONFIRM_TIMEOUT" : "BROKER_UNAVAILABLE";
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "CONFIRM_INTERRUPTED";
        }
    }

    private record Pending(UUID id, CorrelationData data) {}
}
