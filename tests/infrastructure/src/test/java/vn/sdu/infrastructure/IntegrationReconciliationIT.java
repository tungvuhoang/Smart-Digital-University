package vn.sdu.infrastructure;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.await;

class IntegrationReconciliationIT {
    @TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.ON_SUCCESS) Path directory;

    @Test
    void exactAccountingReadBackRecoversExhaustedTaskWithoutAnotherAttempt() throws Exception {
        try (var simulator = new AccountingSimulatorFixture(directory.resolve("accounting"));
             var esb = new IntegrationIngressFixture(Files.createDirectory(directory.resolve("integration")))) {
            simulator.startDatabase();
            simulator.launch(0);
            esb.start();
            var event = IntegrationIngressFixture.event("payment-recorded");
            var data = event.required("data");
            UUID payment = UUID.fromString(data.required("paymentId").asString());
            UUID invoice = UUID.fromString(data.required("invoiceId").asString());
            assertEquals(200, simulator.send("SubmitPayment", AccountingSimulatorFixture.payment(payment, invoice,
                    data.required("amountVnd").asLong(), data.required("paidAt").asString())).statusCode());
            var settings = new HashMap<>(AccountingAdapterIT.settings(simulator.endpoint().toString(),
                    simulator.passwordFile()));
            settings.put("SDU_INTEGRATION_WORKER_ENABLED", "false");
            settings.put("SDU_INTEGRATION_RECONCILE_ENABLED", "true");
            esb.launch(settings);
            esb.publish(IntegrationIngressFixture.PAYMENT, event);
            esb.awaitReceipt(event, "APPLIED");
            exhaust(esb, payment.toString());
            await("fenced read-only Accounting recovery", () -> "SUCCESS".equals(esb.scalar(
                    "SELECT sync_status FROM target_state WHERE resource_key=?", payment.toString())));
            assertEquals("SUCCESS:6:18:2", esb.scalar("""
                    SELECT status||':'||attempts||':'||total_attempts||':'||retry_cycle
                    FROM integration_tasks WHERE resource_key=?
                    """, payment.toString()));
            assertEquals(2L, esb.scalar("SELECT status_version FROM target_state WHERE resource_key=?", payment.toString()));
            assertEquals(2L, esb.scalar("SELECT count(*) FROM outbox_events"));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_audit WHERE outcome='SUCCESS'"));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_audit WHERE reason='ACCOUNTING_TIMEOUT'"));
        }
    }

    @Test
    void definitiveAccountingConflictAfterExhaustionPreservesPaidInvoiceAndLedger() throws Exception {
        try (var simulator = new AccountingSimulatorFixture(directory.resolve("accounting"));
             var billing = new BillingInboxFixture(Files.createDirectory(directory.resolve("billing")));
             var esb = new IntegrationIngressFixture(Files.createDirectory(directory.resolve("integration")), billing.rabbit)) {
            simulator.startDatabase();
            simulator.launch(0);
            billing.start();
            esb.start();
            var core = billing.apps.launch("billing", Map.of());
            var student = billing.apps.launch("student", Map.of());
            var enrollment = billing.apps.launch("enrollment", Map.of());
            var finance = billing.apps.foundation().financeAdminToken();
            var admin = billing.apps.foundation().systemAdminToken();
            UUID invoice = UUID.randomUUID();
            try (var db = billing.apps.connection("billing")) {
                BillingPaymentSchemaIT.issue(db, invoice, UUID.randomUUID(), UUID.randomUUID());
            }
            var paid = BillingGatewayIT.expectJson(BillingPaymentIT.pay(core.origin(), invoice, finance,
                    UUID.randomUUID().toString(), "{}"), 201);
            UUID payment = UUID.fromString(paid.required("paymentId").asString());
            var event = (tools.jackson.databind.node.ObjectNode) BillingInboxFixture.JSON.readTree(
                    (String) billing.scalar("SELECT payload::text FROM outbox_events WHERE aggregate_id=? AND event_type='PaymentRecorded.v1'",
                            invoice));
            long amount = paid.required("amountVnd").asLong();
            String timestamp = paid.required("paidAt").asString();
            assertEquals(200, simulator.send("SubmitPayment", AccountingSimulatorFixture.payment(payment, invoice,
                    amount + 1, timestamp)).statusCode());
            var settings = new HashMap<>(AccountingAdapterIT.settings(simulator.endpoint().toString(),
                    simulator.passwordFile()));
            settings.put("SDU_INTEGRATION_WORKER_ENABLED", "false");
            settings.put("SDU_INTEGRATION_RECONCILE_ENABLED", "true");
            settings.putAll(billing.apps.integrationIdentity());
            settings.put("SDU_INTEGRATION_BILLING_BASE_URL", core.origin().toString());
            settings.put("SDU_INTEGRATION_ENROLLMENT_BASE_URL", enrollment.origin().toString());
            settings.put("SDU_INTEGRATION_STUDENT_BASE_URL", student.origin().toString());
            esb.launch(settings);
            esb.publish(IntegrationIngressFixture.PAYMENT, event);
            esb.awaitReceipt(event, "APPLIED");
            exhaust(esb, payment.toString(), "5 minutes");
            String reconcile = "/api/v1/integrations/reconcile";
            var reason = "Inspect exhausted payment";
            var command = BillingInboxFixture.JSON.createObjectNode().put("target", "ACCOUNTING")
                    .put("resourceKey", payment.toString()).put("reason", reason).toString();
            BillingGatewayIT.expect(IntegrationApiIT.request(esb.origin(), "POST", reconcile, finance, command, Map.of()),
                    403, "FORBIDDEN");
            esb.execute("""
                    CREATE FUNCTION reject_reconciliation_incident() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        IF NEW.action='INTEGRATION_INTEGRITY_INCIDENT' THEN
                            RAISE EXCEPTION 'Controlled reconciliation incident audit failure';
                        END IF;
                        RETURN NEW;
                    END $$;
                    CREATE TRIGGER reject_reconciliation_incident BEFORE INSERT ON integration_audit
                        FOR EACH ROW EXECUTE FUNCTION reject_reconciliation_incident()
                    """);
            assertTrue(BillingGatewayIT.expectJson(IntegrationApiIT.request(esb.origin(), "POST", reconcile, admin,
                    command, Map.of()), 202).required("accepted").asBoolean());
            assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_audit WHERE reason=? AND outcome='SUCCESS'", reason));
            esb.awaitReconciliationFailure();
            assertEquals("FAILED", esb.scalar("SELECT sync_status FROM target_state"));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM outbox_events"));
            esb.execute("""
                    DROP TRIGGER reject_reconciliation_incident ON integration_audit;
                    UPDATE target_state SET lease_until=clock_timestamp()-interval '1 second';
                    UPDATE integration_tasks SET lease_until=clock_timestamp()-interval '1 second';
                    """);
            AccountingAdapterIT.waitForStatus(esb, payment, "FAILED_NONRETRYABLE", "IDEMPOTENCY_CONFLICT");
            assertEquals("FAILED_NONRETRYABLE:6:18:2", esb.scalar("""
                    SELECT status||':'||attempts||':'||total_attempts||':'||retry_cycle
                    FROM integration_tasks WHERE resource_key=?
                    """, payment.toString()));
            assertEquals(2L, esb.scalar("SELECT status_version FROM target_state WHERE resource_key=?", payment.toString()));
            assertEquals(2L, esb.scalar("SELECT count(*) FROM outbox_events"));
            assertEquals(1L, esb.scalar("""
                    SELECT count(*) FROM integration_audit WHERE action='INTEGRATION_INTEGRITY_INCIDENT'
                    AND reason='IDEMPOTENCY_CONFLICT' AND metadata->>'priorErrorCode'='ACCOUNTING_TIMEOUT'
                    """));
            assertEquals("PAID", billing.scalar("SELECT status FROM invoices WHERE invoice_id=?", invoice));
            var task = esb.scalar("SELECT task_id FROM integration_tasks WHERE resource_key=?", payment.toString());
            String replay = "/api/v1/integrations/tasks/" + task + "/replay";
            BillingGatewayIT.expect(IntegrationApiIT.request(esb.origin(), "POST", replay, admin,
                    "{\"reason\":\"Inspect conflict without correction\"}", Map.of("Idempotency-Key", UUID.randomUUID().toString())),
                    409, "INTEGRATION_NOT_REPLAYABLE");
            assertEquals(0L, esb.scalar("SELECT count(*) FROM idempotency_requests"));
            try (var db = simulator.connect("legacy_accounting_runtime"); var sql = db.createStatement();
                 var rows = sql.executeQuery("SELECT payment_id,invoice_id,amount_vnd FROM ledger_records")) {
                assertTrue(rows.next());
                assertEquals(payment, rows.getObject(1, UUID.class));
                assertEquals(invoice, rows.getObject(2, UUID.class));
                assertEquals(amount + 1, rows.getLong(3));
                assertFalse(rows.next());
            }
            verifyReplayAfterCorrectedAccountingReadBack(esb, billing, core, simulator, settings, admin, finance);
        }
    }

    private static void verifyReplayAfterCorrectedAccountingReadBack(IntegrationIngressFixture esb,
            BillingInboxFixture billing, S1Applications.Application core, AccountingSimulatorFixture simulator,
            Map<String, String> settings, String admin, String finance) throws Exception {
        UUID invoice = UUID.randomUUID();
        try (var db = billing.apps.connection("billing")) {
            BillingPaymentSchemaIT.issue(db, invoice, UUID.randomUUID(), UUID.randomUUID());
        }
        var paid = BillingGatewayIT.expectJson(BillingPaymentIT.pay(core.origin(), invoice, finance,
                UUID.randomUUID().toString(), "{}"), 201);
        UUID payment = UUID.fromString(paid.required("paymentId").asString());
        long amount = paid.required("amountVnd").asLong();
        String timestamp = paid.required("paidAt").asString();
        assertEquals(200, simulator.send("SubmitPayment", AccountingSimulatorFixture.payment(payment, invoice,
                amount, timestamp)).statusCode());
        var event = (tools.jackson.databind.node.ObjectNode) BillingInboxFixture.JSON.readTree(
                (String) billing.scalar("SELECT payload::text FROM outbox_events WHERE aggregate_id=? AND event_type='PaymentRecorded.v1'",
                        invoice));
        var distort = new java.util.concurrent.atomic.AtomicBoolean(true);
        var submissions = new java.util.concurrent.atomic.AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try (var http = java.net.http.HttpClient.newHttpClient()) {
            server.createContext("/ws/accounting", exchange -> {
                try (exchange) {
                    var action = exchange.getRequestHeaders().getFirst("SOAPAction");
                    boolean submit = action.contains("SubmitPayment");
                    if (submit) submissions.incrementAndGet();
                    var request = java.net.http.HttpRequest.newBuilder(simulator.endpoint())
                            .header("Content-Type", "text/xml; charset=UTF-8").header("SOAPAction", action)
                            .header("Authorization", exchange.getRequestHeaders().getFirst("Authorization"))
                            .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(exchange.getRequestBody().readAllBytes()))
                            .build();
                    var reply = http.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
                    var xml = reply.body();
                    if (distort.get() && !submit && xml.contains(payment.toString())) {
                        xml = xml.replace(">" + amount + "</", ">" + (amount + 1) + "</");
                    }
                    byte[] body = xml.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/xml; charset=UTF-8");
                    exchange.sendResponseHeaders(reply.statusCode(), body.length);
                    exchange.getResponseBody().write(body);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
            esb.kill();
            var relayed = new HashMap<>(settings);
            relayed.put("SDU_ACCOUNTING_SOAP_URL", "http://127.0.0.1:" + server.getAddress().getPort() + "/ws/accounting");
            esb.launch(relayed);
            esb.publish(IntegrationIngressFixture.PAYMENT, event);
            esb.awaitReceipt(event, "APPLIED");
            exhaust(esb, payment.toString());
            AccountingAdapterIT.waitForStatus(esb, payment, "FAILED_NONRETRYABLE", "IDEMPOTENCY_CONFLICT");
            var task = esb.scalar("SELECT task_id FROM integration_tasks WHERE resource_key=?", payment.toString());
            String path = "/api/v1/integrations/tasks/" + task + "/replay";
            var headers = Map.of("Idempotency-Key", UUID.randomUUID().toString());
            String body = "{\"reason\":\"Corrected the Accounting read-back intermediary\"}";
            BillingGatewayIT.expect(IntegrationApiIT.request(esb.origin(), "POST", path, admin, body, headers),
                    409, "INTEGRATION_NOT_REPLAYABLE");
            distort.set(false);
            BillingGatewayIT.expect(IntegrationApiIT.request(esb.origin(), "POST", path, finance, body, headers),
                    403, "FORBIDDEN");
            var accepted = IntegrationApiIT.request(esb.origin(), "POST", path, admin, body, headers);
            var result = BillingGatewayIT.expectJson(accepted, 202);
            assertEquals(3, result.required("retryCycle").asInt());
            assertEquals(18, result.required("totalAttempts").asLong());
            assertEquals(accepted.body(), IntegrationApiIT.request(esb.origin(), "POST", path, admin, body, headers).body());
            esb.kill();
            relayed.put("SDU_INTEGRATION_WORKER_ENABLED", "true");
            esb.launch(relayed);
            AccountingAdapterIT.waitForStatus(esb, payment, "SUCCESS", null);
            assertEquals(0, submissions.get());
            assertEquals("PAID", billing.scalar("SELECT status FROM invoices WHERE invoice_id=?", invoice));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void incompleteReadBackAndReplacedClaimCannotCommitAnAccountingOutcome() throws Exception {
        var replyReady = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var completed = new CountDownLatch(1);
        var responseCount = new java.util.concurrent.atomic.AtomicInteger();
        var submissions = new java.util.concurrent.atomic.AtomicInteger();
        var event = IntegrationIngressFixture.event("payment-recorded");
        var data = event.required("data");
        String key = data.required("paymentId").asString();
        var response = new java.util.concurrent.atomic.AtomicReference<>(
                "<paymentId>" + key + "</paymentId><status>POSTED</status>");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ws/accounting", exchange -> {
            try (exchange) {
                if (exchange.getRequestHeaders().getFirst("SOAPAction").contains("SubmitPayment")) submissions.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                int turn = responseCount.incrementAndGet();
                if (turn == 1) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                if (turn == 3) {
                    replyReady.countDown();
                    if (!release.await(8, TimeUnit.SECONDS)) throw new java.io.IOException("Fixture barrier timeout");
                }
                byte[] bytes = AccountingSimulatorFixture.envelope("""
                        <GetPaymentStatusResponse xmlns="urn:sdu:legacy:accounting:v1">%s</GetPaymentStatusResponse>
                        """.formatted(response.get())).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/xml; charset=UTF-8");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                if (turn == 3) completed.countDown();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try (var esb = new IntegrationIngressFixture(directory)) {
            esb.start();
            var credential = Files.writeString(directory.resolve("soap-fixture-password"), "fixture-accounting");
            var settings = new HashMap<>(AccountingAdapterIT.settings(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/ws/accounting", credential));
            settings.put("SDU_INTEGRATION_WORKER_ENABLED", "false");
            settings.put("SDU_INTEGRATION_RECONCILE_ENABLED", "true");
            esb.launch(settings);
            esb.publish(IntegrationIngressFixture.PAYMENT, event);
            esb.awaitReceipt(event, "APPLIED");
            exhaust(esb, key);
            for (int turn = 1; turn <= 2; turn++) {
                int expected = turn;
                await("unverified probe released its lease", () -> responseCount.get() == expected
                        && Boolean.TRUE.equals(esb.scalar("SELECT claim_token IS NULL FROM target_state")));
                assertNull(esb.scalar("SELECT last_verified_at FROM target_state"));
                assertEquals("FAILED", esb.scalar("SELECT sync_status FROM target_state"));
                if (turn == 1) esb.update("UPDATE target_state SET next_reconcile_at=clock_timestamp()");
            }
            response.set("""
                    <paymentId>%s</paymentId><status>POSTED</status><invoiceId>%s</invoiceId><amountVnd>%d</amountVnd>
                    <paidAt>%s</paidAt><acceptedReference>ACC-fixture</acceptedReference><acceptedAt>%s</acceptedAt>
                    """.formatted(key, data.required("invoiceId").asString(), data.required("amountVnd").asLong(),
                    data.required("paidAt").asString(), data.required("paidAt").asString()));
            esb.update("UPDATE target_state SET next_reconcile_at=clock_timestamp()");
            assertTrue(replyReady.await(8, TimeUnit.SECONDS));
            // Replace the fence while the response is held. Both statements complete before releasing the reply.
            UUID replacement = UUID.randomUUID();
            esb.update("UPDATE target_state SET claim_token=?,lease_until=clock_timestamp()+interval '60 seconds'", replacement);
            esb.update("UPDATE integration_tasks SET claim_token=?,lease_until=clock_timestamp()+interval '60 seconds'", replacement);
            esb.execute("""
                    CREATE TABLE reconciliation_fence_observed (seen boolean NOT NULL);
                    GRANT INSERT ON reconciliation_fence_observed TO integration_runtime;
                    CREATE FUNCTION observe_completion_statement() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN INSERT INTO reconciliation_fence_observed VALUES (true); RETURN NULL; END $$;
                    CREATE TRIGGER observe_completion_statement AFTER UPDATE OF lease_owner ON integration_tasks
                        FOR EACH STATEMENT EXECUTE FUNCTION observe_completion_statement()
                    """);
            release.countDown();
            assertTrue(completed.await(5, TimeUnit.SECONDS));
            await("stale completion checked its fence", () -> 1L == (long) esb.scalar(
                    "SELECT count(*) FROM reconciliation_fence_observed"));
            assertEquals(replacement, esb.scalar("SELECT claim_token FROM target_state"));
            assertEquals("FAILED", esb.scalar("SELECT sync_status FROM target_state"));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM outbox_events"));
            assertEquals(0, submissions.get());
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    static void exhaust(IntegrationIngressFixture esb, String key) throws Exception {
        exhaust(esb, key, "0 seconds");
    }

    private static void exhaust(IntegrationIngressFixture esb, String key, String reconcileDelay) throws Exception {
        try (var connection = esb.connect()) {
            connection.setAutoCommit(false);
            try (var head = connection.prepareStatement("""
                    UPDATE target_state SET sync_status='FAILED',next_reconcile_at=clock_timestamp()+?::interval WHERE resource_key=?
                    """); var task = connection.prepareStatement("""
                    UPDATE integration_tasks SET status='FAILED',attempts=6,total_attempts=18,retry_cycle=2,
                        last_error_code='ACCOUNTING_TIMEOUT',error_category='RETRYABLE',completed_at=clock_timestamp()
                    WHERE task_id=(SELECT active_task_id FROM target_state WHERE resource_key=?)
                    """); var audit = connection.prepareStatement("""
                    INSERT INTO integration_audit(audit_id,task_id,event_id,actor,action,reason,correlation_id,outcome,metadata)
                    SELECT gen_random_uuid(),task_id,event_id,'service:integration-worker',
                        'INTEGRATION_TASK_COMPLETED','ACCOUNTING_TIMEOUT',correlation_id,'FAILED','{}'
                    FROM integration_tasks WHERE task_id=(SELECT active_task_id FROM target_state WHERE resource_key=?)
                    """)) {
                head.setString(1, reconcileDelay);
                head.setString(2, key);
                assertEquals(1, head.executeUpdate());
                for (var statement : java.util.List.of(task, audit)) {
                    statement.setString(1, key);
                    assertEquals(1, statement.executeUpdate());
                }
            }
            connection.commit();
        }
    }
}
