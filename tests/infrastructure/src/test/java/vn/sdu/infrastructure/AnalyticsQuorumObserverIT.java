package vn.sdu.infrastructure;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.await;

class AnalyticsQuorumObserverIT {
    private static final String QUEUE = "sdu.analytics.events.v1";
    private static final String RESOURCE = "/api/sdu/analytics/quorum-depth";
    @TempDir Path directory;

    @Test
    void observesOnlyTheAllowlistedQueueAcrossDeliveryRecoveryAndRestart() throws Exception {
        try (var broker = new CoreRecoveryBroker(directory.resolve("rabbit"));
             var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build()) {
            broker.start();
            String password = broker.installQuorumObserver();
            String observer = credentials("sdu_quorum_observer", password);
            var probe = new Probe(broker, http, observer);
            assertEquals(401, probe.get(RESOURCE, "GET", credentials("sdu_quorum_observer", "wrong")).statusCode());
            assertEquals(405, probe.get(RESOURCE, "POST", observer).statusCode());
            assertEquals(400, probe.get(RESOURCE + "?queue=another", "GET", observer).statusCode());
            assertEquals(401, probe.get("/api/overview", "GET", observer).statusCode());
            assertEquals(401, probe.get("/api/queues/sdu/" + QUEUE, "DELETE", observer).statusCode());
            assertTrue(probe.depth(0, 0));
            broker.freeze(true);
            try {
                assertThrows(java.net.http.HttpTimeoutException.class, probe::measure);
            } finally {
                broker.freeze(false);
            }
            var event = AnalyticsInboxIT.event("section-published-v1");
            try (var connection = broker.connect(); var channel = connection.createChannel()) {
                broker.replay(channel, CoreRecoveryBroker.SECTION, AnalyticsInboxIT.properties(event),
                        BillingInboxFixture.JSON.writeValueAsBytes(event));
                assertTrue(probe.depth(1, 0));
                var delivery = channel.basicGet(QUEUE, false);
                assertNotNull(delivery);
                assertTrue(probe.depth(0, 1));
                channel.basicNack(delivery.getEnvelope().getDeliveryTag(), false, true);
                await("NACK remains visible as ready or checked out", () -> {
                    var sample = probe.measure();
                    long ready = sample.required("ready").asLong();
                    assertEquals(1, ready + sample.required("unacked").asLong());
                    return ready == 1;
                });
            }
            broker.restart();
            assertTrue(probe.depth(1, 0));
            try (var connection = broker.connect(); var channel = connection.createChannel()) {
                var delivery = channel.basicGet(QUEUE, false);
                assertNotNull(delivery);
                assertTrue(probe.depth(0, 1));
                channel.basicAck(delivery.getEnvelope().getDeliveryTag(), false);
                await("ACK applied by quorum", () -> probe.depth(0, 0));
                channel.queueDelete(QUEUE);
                assertEquals(503, probe.get(RESOURCE, "GET", observer).statusCode());
            }
            broker.pause();
            try {
                assertNotEquals(200, probe.get(RESOURCE, "GET", observer).statusCode());
            } catch (java.io.IOException expected) {
                // The management listener may have stopped with the application.
            }
        }
    }

    record Probe(CoreRecoveryBroker broker, HttpClient http, String auth) {
        HttpResponse<String> get(String path, String method, String authorization) throws Exception {
            String base = broker.environment("analytics").get("SDU_RABBIT_MANAGEMENT_URI");
            var request = HttpRequest.newBuilder(URI.create(base + path))
                    .header("X-SDU-Observation-Id", java.util.UUID.randomUUID().toString().replace("-", ""))
                    .timeout(Duration.ofSeconds(4)).header("Authorization", "Basic " + authorization)
                    .method(method, HttpRequest.BodyPublishers.noBody()).build();
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }

        JsonNode measure() throws Exception {
            var response = get(RESOURCE, "GET", auth);
            assertEquals(200, response.statusCode(), response.body());
            var sample = BillingInboxFixture.JSON.readTree(response.body());
            assertEquals(response.request().headers().firstValue("X-SDU-Observation-Id").orElseThrow(),
                    sample.required("observationId").asString());
            assertEquals("sdu", sample.required("vhost").asString());
            assertEquals(QUEUE, sample.required("queue").asString());
            return sample;
        }

        boolean depth(int ready, int unacked) throws Exception {
            var sample = measure();
            return sample.required("ready").asLong() == ready && sample.required("unacked").asLong() == unacked;
        }
    }

    static String credentials(String user, String password) {
        return Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }
}
