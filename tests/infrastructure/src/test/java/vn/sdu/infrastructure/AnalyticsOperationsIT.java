package vn.sdu.infrastructure;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.await;
import static vn.sdu.infrastructure.BillingReadIT.expect;
import static vn.sdu.infrastructure.BillingReadIT.get;

class AnalyticsOperationsIT {
    private static final String QUEUE = "sdu.analytics.events.v1";
    @TempDir Path directory;

    @Test
    void approvedObserverDistinguishesVerifiedEmptyFromAnUnacknowledgedDelivery() throws Exception {
        try (var broker = new CoreRecoveryBroker(directory.resolve("rabbit")); var http = HttpClient.newHttpClient()) {
            broker.start();
            var quorum = new AnalyticsQuorumObserverIT.Probe(broker, http,
                    AnalyticsQuorumObserverIT.credentials("sdu_quorum_observer", broker.installQuorumObserver()));
            Map<String, String> config = broker.environment("analytics");
            String secret = Files.readString(Path.of(config.get("SDU_RABBIT_OBSERVER_PASSWORD_FILE"))).strip();
            String observer = Base64.getEncoder().encodeToString(
                    ("sdu_observer:" + secret).getBytes(StandardCharsets.UTF_8));
            String queue = config.get("SDU_RABBIT_MANAGEMENT_URI") + "/api/queues/sdu/" + QUEUE;
            String directTotals = "?disable_stats=true&enable_queue_totals=true";
            await("observer reports an idle Analytics queue", () ->
                    observe(queue + directTotals, observer).path("messages").asLong(-1) == 0);
            var event = AnalyticsInboxIT.event("section-published-v1");
            try (var connection = broker.connect(); var channel = connection.createChannel()) {
                broker.replay(channel, CoreRecoveryBroker.SECTION, AnalyticsInboxIT.properties(event),
                        BillingInboxFixture.JSON.writeValueAsBytes(event));
                var delivery = channel.basicGet(QUEUE, false);
                assertNotNull(delivery);
                assertEquals(event.required("eventId").asString(), delivery.getProps().getMessageId());
                assertEquals(0, channel.queueDeclarePassive(QUEUE).getMessageCount());

                var direct = observe(queue + directTotals, observer);
                assertTrue(quorum.depth(0, 1), "A held delivery must remain visible in consistent quorum state");
                await("management eventually reports the same held delivery", () ->
                        observe(queue + directTotals, observer).path("messages_unacknowledged").asLong(-1) == 1);
                System.out.printf("Held delivery: coarse ready/unacked=%s/%s, consistent ready/unacked=0/1%n",
                        direct.path("messages_ready"), direct.path("messages_unacknowledged"));
                channel.basicAck(delivery.getEnvelope().getDeliveryTag(), false);
            }
        }
    }

    private static JsonNode observe(String uri, String observer) throws Exception {
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
            var response = client.send(HttpRequest.newBuilder(URI.create(uri)).timeout(Duration.ofSeconds(4))
                    .header("Authorization", "Basic " + observer).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), "Approved observer must be able to inspect queue depth");
            return BillingInboxFixture.JSON.readTree(response.body());
        }
    }

    @Test
    void missingBindingOnEmptyQueueIsPersistedAndSurvivesRestart() throws Exception {
        try (var fixture = new BillingInboxFixture(directory)) {
            fixture.start();
            var apps = fixture.apps;
            apps.migrateAnalytics();
            var broker = fixture.rabbit;
            var peers = apps.foundation();
            var enrollment = apps.launch("enrollment", Map.of());
            var student = apps.launch("student", Map.of());
            broker.installQuorumObserver();
            var env = broker.environment("analytics");
            var topologySecret = Path.of(env.get("SDU_RABBIT_OBSERVER_PASSWORD_FILE"));
            env.put("SDU_RABBIT_QUORUM_OBSERVER_PASSWORD_FILE",
                    topologySecret.resolveSibling("quorum-observer").toString());
            env.put("SDU_ANALYTICS_INBOX_ENABLED", "true");
            env.put("SDU_ANALYTICS_OPERATIONS_ENABLED", "true");
            env.put("SDU_ANALYTICS_ENROLLMENT_BASE_URL", enrollment.origin().toString());
            env.put("SDU_ANALYTICS_STUDENT_BASE_URL", student.origin().toString());
            env.put("SDU_ANALYTICS_CLIENT_SECRET_FILE", apps.serviceSecret("analytics").toString());
            var first = apps.launch("analytics", env);
            String dashboard = "/api/v1/dashboard?termId=" + UUID.randomUUID();
            String system = peers.systemAdminToken();
            await("valid operational observation", () -> sample(apps, "valid"));
            assertEquals("INCOMPLETE", expect(get(first.origin(), dashboard, system), 200).required("freshnessStatus").asString());
            UUID term = UUID.randomUUID();
            String observed = "/api/v1/dashboard?termId=" + term;
            Instant open = Instant.now().minusSeconds(30).truncatedTo(ChronoUnit.SECONDS);
            var lifecycle = BillingInboxFixture.lifecycle(term, UUID.randomUUID(), false, 2, 450000);
            lifecycle.put("registrationOpenAt", open.toString()).put("readyAt", open.toString())
                    .put("openedAt", open.toString()).put("registrationCloseAt", open.plusSeconds(3600).toString())
                    .put("paymentDueAt", open.plusSeconds(7200).toString());
            fixture.publish(BillingInboxFixture.event(BillingInboxFixture.OPEN, lifecycle).put("occurredAt", open.toString()));
            await("OPEN projection observed", () -> (boolean) apps.scalar("analytics",
                    "SELECT EXISTS (SELECT FROM term_projection WHERE term_id=?)", term.toString()));
            assertEquals("INCOMPLETE", freshness(first, observed, system));
            // The archive certification transaction is exercised in AnalyticsArchiveRecoveryIT.
            try (var db = apps.connection("analytics"); var sql = db.createStatement()) {
                sql.executeUpdate("""
                        INSERT INTO analytics_baseline(cut_at,inventory_digest,actor,audit_reference,topology,reconciliation)
                        VALUES (statement_timestamp(),repeat('a',64),'fixture','AT-107-established','{}','{}')
                        """);
            }
            await("healthy quiet OPEN", () -> "FRESH".equals(freshness(first, observed, system)));
            var quiet = expect(get(first.origin(), observed, peers.academicAdminToken()), 200);
            assertFalse(quiet.required("snapshotComplete").asBoolean());
            assertEquals(0, quiet.at("/academic/activeRegistrations").asInt(-1));
            broker.pause();
            try {
                await("outage degrades established baseline", () -> "STALE".equals(freshness(first, observed, system)));
                assertEquals("INCOMPLETE", freshness(first, dashboard, system));
            } finally {
                broker.resume();
            }
            await("broker recovery restores quiet-term freshness", () -> "FRESH".equals(freshness(first, observed, system)));
            assertEquals(0, broker.depth(QUEUE));
            try (var connection = broker.connect(); var channel = connection.createChannel()) {
                channel.queueUnbind(QUEUE, CoreRecoveryBroker.EXCHANGE, CoreRecoveryBroker.SECTION);
                await("durable gap from missing binding", () -> sample(apps, """
                        EXISTS (SELECT FROM analytics_recovery_gap WHERE repaired_by IS NULL)
                        """));
                assertEquals(0, broker.depth(QUEUE));
                assertEquals("INCOMPLETE", expect(get(first.origin(), dashboard, system), 200)
                        .required("freshnessStatus").asString());
                assertEquals("STALE", freshness(first, observed, system));
                AnalyticsRuntimeFixture.stop(first.process());
                channel.queueBind(QUEUE, CoreRecoveryBroker.EXCHANGE, CoreRecoveryBroker.SECTION);
            }
            var restarted = apps.launch("analytics", env);
            await("new sample after restart", () -> sample(apps, "valid"));
            assertTrue(sample(apps, "EXISTS (SELECT FROM analytics_recovery_gap WHERE repaired_by IS NULL)"));
            assertEquals("STALE", freshness(restarted, observed, system));
        }
    }

    private static String freshness(S1Applications.Application app, String path, String token) throws Exception {
        return expect(get(app.origin(), path, token), 200).required("freshnessStatus").asString();
    }

    private static boolean sample(S1Applications apps, String expression) throws Exception {
        try (var connection = apps.connection("analytics"); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT " + expression + " FROM analytics_operational_sample")) {
            return rows.next() && rows.getBoolean(1);
        }
    }
}
