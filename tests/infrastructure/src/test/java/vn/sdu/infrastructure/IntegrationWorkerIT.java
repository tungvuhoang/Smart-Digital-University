package vn.sdu.infrastructure;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.await;

class IntegrationWorkerIT {
    private static final Instant START = Instant.parse("2026-12-06T00:00:00Z");
    private static final String MATCH = "{\"outcome\":\"MATCHED\"}";
    private static final String MISMATCH = "{\"outcome\":\"MISMATCH\"}";
    private static final String TRANSIENT = """
            {"outcome":"RETRYABLE","code":"REMOTE_TIMEOUT","connectivityFailure":true,"retryAfterSeconds":25}
            """;
    @TempDir(cleanup = CleanupMode.ON_SUCCESS) Path directory;

    @Test
    void persistsRetryFloorAndDebitsSixTurnsAcrossOpenAndHalfOpen() throws Exception {
        var remoteCalls = new AtomicInteger();
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new Remote((key, operation) -> {
                 remoteCalls.incrementAndGet();
                 return TRANSIENT;
             })) {
            esb.start();
            esb.launch();
            String key = seed(esb, UUID.randomUUID(), "fixture:payment");
            esb.kill();
            launch(esb, remote);
            for (int attempt = 1; attempt <= 5; attempt++) {
                int expected = attempt;
                await("persisted retry " + attempt, () -> Integer.valueOf(expected).equals(esb.scalar("""
                        SELECT attempts FROM integration_tasks WHERE resource_key=? AND status='RETRYING'
                        """, key)));
                if (attempt == 1) {
                    assertTrue((boolean) esb.scalar("""
                            SELECT next_attempt_at >= updated_at+interval '25 seconds'
                            FROM integration_tasks WHERE resource_key=?
                            """, key));
                    esb.kill();
                    launch(esb, remote);
                    assertEquals(1, attempts(esb, key), "Restart must respect the stored schedule");
                }
                if (attempt < 5) makeDue(esb, key);
            }
            // The first failure occurred before restart. Include a fresh target turn to open the breaker.
            String other = seed(esb, UUID.randomUUID(), "fixture:other");
            await("fifth connectivity failure since restart", () -> "RETRYING".equals(status(esb, other)));
            makeDue(esb, key);
            var observed = directory.resolve("clock-observed");
            var stillOpen = START.plusSeconds(1).toString();
            Files.writeString(directory.resolve("clock"), stillOpen);
            await("worker observes the OPEN circuit with due work", () ->
                    Files.exists(observed) && stillOpen.equals(Files.readString(observed)));
            assertEquals(5, attempts(esb, key));
            assertEquals(6, remoteCalls.get());
            assertEquals(1d, esb.metric("sdu.integration.breaker.state?tag=target:ACCOUNTING"));
            assertEquals(6d, esb.metric("sdu.integration.retries"));
            makeDue(esb, other);
            Files.writeString(directory.resolve("clock"), START.plusSeconds(61).toString());
            await("exhaustion on a HALF_OPEN task turn", () -> "FAILED".equals(status(esb, key)));
            assertEquals(6, attempts(esb, key));
            assertEquals(1, attempts(esb, other), "Failed probe opens the circuit before a second execution");
            assertEquals(7, remoteCalls.get());
            assertEquals(0, esb.scalar("SELECT retry_cycle FROM integration_tasks WHERE resource_key=?", key));
            assertEquals(6L, esb.scalar("SELECT total_attempts FROM integration_tasks WHERE resource_key=?", key));
            assertEquals(1d, esb.metric("sdu.integration.tasks?tag=state:FAILED"));
            assertEquals(1L, esb.scalar("""
                    SELECT count(*) FROM outbox_events WHERE payload->'data'->>'resourceKey'=?
                        AND payload->'data'->>'syncStatus'='FAILED'
                    """, key));
        }
    }

    @Test
    void serializesRemoteKeysAndFencesExpiredCompletionAndReplacement() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var blockedKey = new java.util.concurrent.atomic.AtomicReference<String>();
        var firstCalls = new AtomicInteger();
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new Remote((key, operation) -> {
                 if (key.equals(blockedKey.get()) && firstCalls.incrementAndGet() == 1) {
                     entered.countDown();
                     if (!release.await(9, TimeUnit.SECONDS)) throw new IllegalStateException("Barrier timed out");
                     return MISMATCH;
                 }
                 return MATCH;
             })) {
            esb.start();
            esb.launch();
            String first = seed(esb, UUID.randomUUID(), "fixture:shared");
            blockedKey.set(first);
            launchAfterStop(esb, remote);
            assertTrue(entered.await(12, TimeUnit.SECONDS));
            assertEquals(1, attempts(esb, first));
            String sameRemote = seed(esb, UUID.randomUUID(), "fixture:shared");
            String independent = seed(esb, UUID.randomUUID(), "fixture:different");
            await("independent resource finishes while original read-back is blocked", () -> "SUCCESS".equals(status(esb, independent)));
            assertEquals(0, attempts(esb, sameRemote));
            try (var db = esb.connect(); var query = db.prepareStatement("""
                    SELECT task_id FROM integration_tasks WHERE resource_key=? FOR UPDATE NOWAIT
                    """)) {
                query.setString(1, first);
                assertTrue(query.executeQuery().next(), "Network wait must not hold the task lock");
            }
            var old = esb.scalar("SELECT claim_token FROM integration_tasks WHERE resource_key=?", first);
            expire(esb, first);
            makeDue(esb, first);
            await("both resources finish after expired work is reclaimed", () ->
                    "SUCCESS".equals(status(esb, first)) && "SUCCESS".equals(status(esb, sameRemote)));
            release.countDown();
            assertNotNull(old);
            assertEquals(2, attempts(esb, first));
            assertEquals(1d, esb.metric("sdu.integration.expired.leases"));
            assertEquals(2, firstCalls.get(), "Expired worker must not execute the mutation");
            assertEquals(1L, esb.scalar("""
                    SELECT count(*) FROM outbox_events WHERE payload->'data'->>'resourceKey'=?
                        AND payload->'data'->>'syncStatus'='SUCCESS'
                    """, first));
        } finally {
            release.countDown();
        }
    }

    @Test
    void rollsBackFailedAuditAndRecoversWithReadBackBeforeAnotherMutation() throws Exception {
        var mutations = new AtomicInteger();
        var reads = new AtomicInteger();
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new Remote((key, operation) -> {
                 if (operation.equals("mutation")) {
                     mutations.incrementAndGet();
                     return MATCH;
                 }
                 reads.incrementAndGet();
                 return mutations.get() == 0 ? MISMATCH : MATCH;
             })) {
            esb.start();
            esb.launch();
            String key = seed(esb, UUID.randomUUID(), "fixture:payment");
            esb.execute("""
                    CREATE FUNCTION worker_hold_debit() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        IF NEW.attempts > OLD.attempts THEN PERFORM pg_advisory_xact_lock(430066); END IF;
                        RETURN NEW;
                    END $$;
                    CREATE TRIGGER worker_hold_debit BEFORE UPDATE ON integration_tasks
                        FOR EACH ROW EXECUTE FUNCTION worker_hold_debit();
                    CREATE FUNCTION worker_fail_audit() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        IF NEW.outcome='SUCCESS' THEN RAISE EXCEPTION 'controlled audit failure'; END IF;
                        RETURN NEW;
                    END $$;
                    CREATE TRIGGER worker_fail_audit BEFORE INSERT ON integration_audit
                        FOR EACH ROW EXECUTE FUNCTION worker_fail_audit()
                    """);
            esb.kill();
            try (var db = esb.connect(); var barrier = db.createStatement()) {
                barrier.execute("SELECT pg_advisory_lock(430066)");
                launch(esb, remote);
                await("debit transaction is waiting after a committed claim", () -> (long) esb.scalar("""
                        SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND objid=430066 AND NOT granted
                        """) > 0);
                assertEquals(0, attempts(esb, key));
                assertEquals(0, reads.get());
                esb.kill();
            }
            esb.execute("DROP TRIGGER worker_hold_debit ON integration_tasks");
            expire(esb, key);
            launch(esb, remote);
            await("remote mutation ran", () -> mutations.get() == 1);
            esb.awaitWorkerFailure();
            assertEquals("PROCESSING", status(esb, key));
            assertEquals(1, attempts(esb, key), "The read-back and mutation share one committed debit");
            assertEquals(0L, esb.scalar("""
                    SELECT count(*) FROM outbox_events WHERE payload->'data'->>'syncStatus'='SUCCESS'
                    """));
            esb.kill();
            esb.execute("DROP TRIGGER worker_fail_audit ON integration_audit");
            expire(esb, key);
            makeDue(esb, key);
            launch(esb, remote);
            await("worker finishes by read-back after restart", () -> "SUCCESS".equals(status(esb, key)));
            assertEquals(1, mutations.get());
            assertTrue(reads.get() >= 2);
            assertEquals(2, attempts(esb, key));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_audit WHERE outcome='SUCCESS'"));
        }
    }

    @Test
    void rechecksDesiredVersionAfterReadBackAndOnlyPublishesLatestCompletion() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var reads = new AtomicInteger();
        var mutations = new AtomicInteger();
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new Remote((key, operation) -> {
                 if (operation.equals("mutation")) {
                     mutations.incrementAndGet();
                     return MATCH;
                 }
                 if (reads.incrementAndGet() == 1) {
                     entered.countDown();
                     if (!release.await(9, TimeUnit.SECONDS)) throw new IllegalStateException("Barrier timed out");
                     return MISMATCH;
                 }
                 return MATCH;
             })) {
            esb.start();
            esb.launch();
            var create = IntegrationIngressFixture.event("enrollment-created");
            var data = create.required("data");
            String resource = data.required("studentId").asString() + ":" + data.required("sectionId").asString();
            esb.publish(IntegrationIngressFixture.CREATED, create);
            esb.awaitReceipt(create, "APPLIED");
            esb.update("UPDATE target_state SET remote_serialization_key='fixture:1:1' WHERE resource_key=?", resource);
            launchAfterStop(esb, remote);
            assertTrue(entered.await(12, TimeUnit.SECONDS));
            var cancel = IntegrationIngressFixture.event("enrollment-cancelled");
            esb.publish(IntegrationIngressFixture.CANCELLED, cancel);
            esb.awaitReceipt(cancel, "APPLIED");
            assertEquals("PENDING", esb.scalar("SELECT sync_status FROM target_state WHERE resource_key=?", resource));
            assertEquals(1, reads.get(), "Newer desired state must wait for the valid logical lease");
            release.countDown();
            await("latest desired version succeeds", () -> "SUCCESS".equals(
                    esb.scalar("SELECT sync_status FROM target_state WHERE resource_key=? AND desired_version=2", resource)));
            assertEquals(0, mutations.get());
            assertEquals("SUPERSEDED", esb.scalar("""
                    SELECT status FROM integration_tasks WHERE resource_key=? AND desired_version=1
                    """, resource));
            assertEquals(0L, esb.scalar("""
                    SELECT count(*) FROM outbox_events WHERE payload->'data'->>'desiredVersion'='1'
                        AND payload->'data'->>'syncStatus' NOT IN ('PENDING','PROCESSING')
                    """));
        } finally {
            release.countDown();
        }
    }

    @Test
    void recoversCrashWithSixthDebitCommittedAndNoSeventhExecution() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var requests = new AtomicInteger();
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new Remote((key, operation) -> {
                 if (requests.incrementAndGet() == 6) {
                     entered.countDown();
                     release.await(9, TimeUnit.SECONDS);
                 }
                 return "{\"outcome\":\"RETRYABLE\",\"code\":\"REMOTE_RATE_LIMITED\"}";
             })) {
            esb.start();
            esb.launch();
            String key = seed(esb, UUID.randomUUID(), "fixture:payment");
            launchAfterStop(esb, remote);
            for (int attempt = 1; attempt <= 5; attempt++) {
                int expected = attempt;
                await("recorded retry " + attempt, () -> Integer.valueOf(expected).equals(esb.scalar("""
                        SELECT attempts FROM integration_tasks WHERE resource_key=? AND status='RETRYING'
                        """, key)));
                makeDue(esb, key);
            }
            assertTrue(entered.await(12, TimeUnit.SECONDS));
            assertEquals(6, attempts(esb, key));
            esb.kill();
            release.countDown();
            expire(esb, key);
            launch(esb, remote);
            await("expired sixth debit becomes a durable failure", () -> "FAILED".equals(status(esb, key)));
            String independent = seed(esb, UUID.randomUUID(), "fixture:independent");
            await("restarted worker still dispatches eligible tasks", () -> "RETRYING".equals(status(esb, independent)));
            assertEquals(7, requests.get(), "Only the independent task may issue a new request");
            assertEquals(6, attempts(esb, key));
            assertEquals(0, esb.scalar("SELECT retry_cycle FROM integration_tasks WHERE resource_key=?", key));
        } finally {
            release.countDown();
        }
    }

    private String seed(IntegrationIngressFixture esb, UUID payment, String remoteKey) throws Exception {
        var event = IntegrationIngressFixture.event("payment-recorded");
        String invoice = UUID.randomUUID().toString();
        event.put("eventId", UUID.randomUUID().toString()).put("aggregateId", invoice);
        ((ObjectNode) event.required("data")).put("paymentId", payment.toString()).put("invoiceId", invoice);
        esb.publish(IntegrationIngressFixture.PAYMENT, event);
        esb.awaitReceipt(event, "APPLIED");
        esb.update("UPDATE target_state SET remote_serialization_key=? WHERE resource_key=?", remoteKey, payment.toString());
        return payment.toString();
    }

    private void launchAfterStop(IntegrationIngressFixture esb, Remote remote) throws Exception {
        esb.kill();
        launch(esb, remote);
    }

    private void launch(IntegrationIngressFixture esb, Remote remote) throws Exception {
        var clock = directory.resolve("clock");
        Files.writeString(clock, START.toString());
        esb.launch(Map.of("SDU_INTEGRATION_WORKER_ENABLED", "true", "SDU_WORKER_FIXTURE_CLOCK", clock.toString(),
                "SDU_WORKER_FIXTURE_ORIGIN", remote.origin()), WorkerRemoteFixture.class);
    }

    private static String status(IntegrationIngressFixture esb, String key) throws Exception {
        return (String) esb.scalar("SELECT status FROM integration_tasks WHERE resource_key=?", key);
    }

    private static int attempts(IntegrationIngressFixture esb, String key) throws Exception {
        return (int) esb.scalar("SELECT attempts FROM integration_tasks WHERE resource_key=?", key);
    }

    private static void makeDue(IntegrationIngressFixture esb, String key) throws Exception {
        esb.update("UPDATE integration_tasks SET next_attempt_at=clock_timestamp() WHERE resource_key=?", key);
    }

    private static void expire(IntegrationIngressFixture esb, String key) throws Exception {
        try (var db = esb.connect(); var target = db.prepareStatement("""
                UPDATE target_state SET lease_until=clock_timestamp()-interval '1 second' WHERE resource_key=?
                """); var task = db.prepareStatement("""
                UPDATE integration_tasks SET lease_until=clock_timestamp()-interval '1 second' WHERE resource_key=?
                """)) {
            db.setAutoCommit(false);
            target.setString(1, key);
            task.setString(1, key);
            target.executeUpdate();
            task.executeUpdate();
            db.commit();
        }
    }

    @FunctionalInterface
    private interface Response {
        String result(String key, String operation) throws Exception;
    }

    private static final class Remote implements AutoCloseable {
        private final HttpServer server;
        private final java.util.concurrent.ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();

        Remote(Response response) throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(threads);
            server.createContext("/", exchange -> {
                try (exchange) {
                    var body = response.result(exchange.getRequestHeaders().getFirst("Resource-Key"),
                            exchange.getRequestURI().getPath().substring(1)).getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                } catch (Exception failure) {
                    throw new java.io.IOException(failure);
                }
            });
            server.start();
        }

        String origin() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        @Override public void close() {
            server.stop(0);
            threads.shutdownNow();
        }
    }
}
