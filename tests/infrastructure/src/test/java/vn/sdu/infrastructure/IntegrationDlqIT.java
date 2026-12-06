package vn.sdu.infrastructure;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

class IntegrationDlqIT {
    @TempDir
    Path directory;

    @Test
    void retainsDeadLetterSourceAndEventIdWithoutReplayingIt() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory)) {
            esb.start();
            var event = IntegrationIngressFixture.event("enrollment-created");
            esb.publish(IntegrationIngressFixture.CREATED, event);
            try (var connection = esb.rabbit.connect(); var channel = connection.createChannel()) {
                var delivery = channel.basicGet(IntegrationIngressFixture.INGRESS, false);
                channel.basicReject(delivery.getEnvelope().getDeliveryTag(), false);
            }
            BillingInboxFixture.await("integration DLQ route", () ->
                    esb.rabbit.ready(IntegrationIngressFixture.DLQ) == 1);
            esb.launch();
            esb.awaitDead(event, "BROKER_DEAD_LETTER");
            assertEquals(IntegrationIngressFixture.INGRESS,
                    esb.scalar("SELECT source_queue FROM dead_messages"));
            assertEquals(IntegrationIngressFixture.CREATED, esb.scalar("SELECT routing_key FROM dead_messages"));
            BillingInboxFixture.await("durably recorded dead letter ACK", () ->
                    esb.rabbit.depth(IntegrationIngressFixture.DLQ) == 0);
            assertEquals(0L, esb.scalar("SELECT count(*) FROM inbox_events"));
            assertEquals(0L, esb.scalar("SELECT count(*) FROM integration_tasks"));
            assertEquals(0, esb.rabbit.ready(IntegrationIngressFixture.INGRESS));
        }
    }
}
