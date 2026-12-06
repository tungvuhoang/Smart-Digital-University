package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.await;
import static vn.sdu.infrastructure.IntegrationOutboxIT.*;

class IntegrationMessagingRecoveryIT {
    @TempDir Path directory;

    @Test
    void reclaimsAfterCrashWithConfirmedBytesIntactAcrossBrokerRestart() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory)) {
            esb.start();
            esb.launch();
            var input = IntegrationIngressFixture.event("payment-recorded");
            esb.publish(IntegrationIngressFixture.PAYMENT, input);
            esb.awaitReceipt(input, "APPLIED");
            esb.kill();
            try (var connection = esb.rabbit.connect(); var channel = connection.createChannel()) {
                var source = channel.basicGet(ANALYTICS, true);
                assertNotNull(source);
                assertEquals(IntegrationIngressFixture.PAYMENT, source.getEnvelope().getRoutingKey());
            }
            var id = (UUID) esb.scalar("SELECT event_id FROM outbox_events");
            var original = body(esb, id);
            esb.execute("""
                    CREATE FUNCTION hold_status_publish() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        IF NEW.status='PUBLISHED' THEN PERFORM pg_advisory_xact_lock(430065); END IF;
                        RETURN NEW;
                    END $$;
                    CREATE TRIGGER hold_status_publish BEFORE UPDATE ON outbox_events
                        FOR EACH ROW EXECUTE FUNCTION hold_status_publish()
                    """);
            try (var db = esb.connect(); var lock = db.createStatement()) {
                lock.execute("SELECT pg_advisory_lock(430065)");
                esb.launch(PUBLISH);
                await("confirm arrived before the mark transaction", () ->
                        esb.rabbit.ready(ANALYTICS) == 1 && (long) esb.scalar("""
                            SELECT count(*) FROM pg_locks
                            WHERE locktype='advisory' AND objid=430065 AND NOT granted
                            """) == 1);
                esb.kill();
            }
            assertEquals("PUBLISHING", esb.scalar("SELECT status FROM outbox_events"));
            assertEquals(1L, esb.scalar("SELECT attempts FROM outbox_events"));
            esb.rabbit.restart();
            assertArrayEquals(original, take(esb, ANALYTICS).getBody());
            esb.execute("""
                    DROP TRIGGER hold_status_publish ON outbox_events;
                    UPDATE outbox_events SET lease_until=clock_timestamp()-interval '1 second'
                    """);
            esb.launch(PUBLISH);
            assertArrayEquals(original, take(esb, ANALYTICS).getBody());
            await("new claim archives after confirmed retry", () ->
                    "PUBLISHED".equals(esb.scalar("SELECT status FROM outbox_events WHERE event_id=?", id)));
            assertEquals(2L, esb.scalar("SELECT attempts FROM outbox_events"));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_tasks"));
        }
    }
}
