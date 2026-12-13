package vn.sdu.analytics.adapters.messaging;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.ConnectionFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.TimeoutException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class AnalyticsArchiveVerifier {
    private static final Map<String, String> PRODUCERS = Map.of(
            "student", "student-service", "catalog", "catalog-service", "enrollment", "enrollment-service",
            "billing", "billing-service", "integration", "integration-service");
    private static final JsonMapper JSON = new JsonMapper();

    private AnalyticsArchiveVerifier() {}

    public static void run(String[] arguments) throws IOException {
        boolean replay = "replay-archive".equals(arguments[0]);
        if (arguments.length != (replay ? 4 : 3) || !PRODUCERS.containsKey(arguments[1])) {
            throw new IllegalArgumentException("Expected verify-archive <producer> <inventory-file>");
        }
        var validator = new InboxEventValidator();
        var pending = new HashSet<UUID>();
        if (replay) {
            for (String id : Files.readAllLines(Path.of(arguments[3]), StandardCharsets.UTF_8)) {
                require(pending.add(UUID.fromString(id)), "Duplicate replay event ID");
            }
            require(!pending.isEmpty(), "Expected explicit replay event IDs");
        }
        try (var lines = Files.newBufferedReader(Path.of(arguments[2]), StandardCharsets.UTF_8);
             var broker = replay ? connect() : null;
             var channel = broker == null ? null : broker.createChannel()) {
            var returned = new AtomicBoolean();
            if (channel != null) {
                channel.confirmSelect();
                channel.addReturnListener(reply -> returned.set(true));
            }
            String line;
            while ((line = lines.readLine()) != null) {
                var row = JSON.readTree(line);
                var body = row.required("body");
                require(PRODUCERS.get(arguments[1]).equals(text(body, "producer")), "Producer mismatch");
                var properties = new MessageProperties();
                properties.setMessageId(text(row, "eventId"));
                properties.setType(text(body, "eventType"));
                properties.setCorrelationId(text(body, "correlationId"));
                properties.setReceivedRoutingKey(text(row, "route"));
                properties.setConsumerQueue(InboxEventValidator.QUEUE);
                properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
                properties.setContentEncoding(StandardCharsets.UTF_8.name());
                var event = validator.read(new Message(JSON.writeValueAsBytes(body), properties));
                require(event.envelopeHash().equals(text(row, "hash")), "Archive payload hash mismatch");
                if (channel == null) {
                    String data = Base64.getEncoder().encodeToString(InboxEventValidator.canonicalBytes(event.data()));
                    System.out.printf("%s,%s,%s,%s,%s,%s,%d,%s,%s%n", arguments[1], event.id(), event.type(),
                            event.envelopeHash(), event.aggregateType(), event.aggregateId(), event.version(), event.dataHash(), data);
                } else if (pending.remove(event.id())) {
                    var original = new AMQP.BasicProperties.Builder().messageId(properties.getMessageId())
                            .type(properties.getType()).correlationId(properties.getCorrelationId()).deliveryMode(2)
                            .contentType(properties.getContentType()).contentEncoding(properties.getContentEncoding()).build();
                    channel.basicPublish("sdu.domain.events.v1", properties.getReceivedRoutingKey(), true, original,
                            InboxEventValidator.canonicalBytes(body));
                    channel.waitForConfirmsOrDie(5_000);
                    require(!returned.get(), "Broker returned archived message");
                    System.out.println(event.id());
                }
            }
            require(pending.isEmpty(), "Replay selection includes events missing from the archive");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Archive replay interrupted", interrupted);
        } catch (TimeoutException timeout) {
            throw new IOException("Archive replay confirmation unknown", timeout);
        }
    }

    private static com.rabbitmq.client.Connection connect() throws IOException, TimeoutException {
        Map<String, String> env = System.getenv();
        var config = new ConnectionFactory();
        config.setHost(env.get("SDU_RABBIT_HOST"));
        config.setPort(Integer.parseInt(env.getOrDefault("SDU_RABBIT_PORT", "5672")));
        config.setVirtualHost("sdu");
        config.setUsername(env.get("SDU_ARCHIVE_REPLAY_AMQP_USER"));
        config.setPassword(Files.readString(Path.of(env.get("SDU_ARCHIVE_REPLAY_AMQP_PASSWORD_FILE"))).strip());
        config.setConnectionTimeout(2_000);
        config.setAutomaticRecoveryEnabled(false);
        return config.newConnection();
    }

    private static String text(JsonNode node, String field) {
        return node.required(field).asString();
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }
}
