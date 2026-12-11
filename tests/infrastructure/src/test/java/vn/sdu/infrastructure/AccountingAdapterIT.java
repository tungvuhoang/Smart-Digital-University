package vn.sdu.infrastructure;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static vn.sdu.infrastructure.AccountingSimulatorFixture.envelope;
import static vn.sdu.infrastructure.BillingInboxFixture.JSON;
import static vn.sdu.infrastructure.BillingInboxFixture.await;

class AccountingAdapterIT {
    private static final String PAYMENT = IntegrationIngressFixture.PAYMENT;
    private static final String PAID_AT = "2026-12-16T02:00:00Z";
    private static final String NS = AccountingSimulatorFixture.NAMESPACE;
    @TempDir Path directory;

    @Test
    void billingCommitsDuringActualOutageAndEsbPostsOnceAfterRestart() throws Exception {
        try (var accounting = new AccountingSimulatorFixture(directory.resolve("accounting"));
             var billing = new BillingInboxFixture(Files.createDirectory(directory.resolve("billing")));
             var esb = new IntegrationIngressFixture(Files.createDirectory(directory.resolve("integration")), billing.rabbit)) {
            accounting.startDatabase();
            accounting.launch(0);
            int port = accounting.endpoint().getPort();
            billing.start();
            esb.start();
            var billingEnvironment = billing.rabbit.environment("billing");
            billingEnvironment.put("SDU_BILLING_OUTBOX_ENABLED", "true");
            var app = billing.apps.launch("billing", billingEnvironment);
            var finance = billing.apps.foundation().financeAdminToken();
            UUID invoice = UUID.randomUUID();
            try (var db = billing.apps.connection("billing")) {
                BillingPaymentSchemaIT.issue(db, invoice, UUID.randomUUID(), UUID.randomUUID());
            }
            esb.launch(settings(accounting.endpoint().toString(), accounting.passwordFile()));
            accounting.stop();
            var response = BillingPaymentIT.pay(app.origin(), invoice, finance, UUID.randomUUID().toString(), "{}");
            assertEquals(201, response.statusCode());
            UUID payment = UUID.fromString(JSON.readTree(response.body()).required("paymentId").asString());
            assertPaid(billing, invoice, payment);
            waitForStatus(esb, payment, "RETRYING", "ACCOUNTING_UNAVAILABLE");
            assertEquals(payment.toString(), esb.scalar(
                    "SELECT remote_serialization_key FROM target_state WHERE resource_key=?", payment.toString()));
            assertEquals(1, esb.scalar("SELECT attempts FROM integration_tasks WHERE resource_key=?", payment.toString()));
            try (var db = accounting.connect("legacy_accounting_runtime"); var query = db.createStatement();
                 var row = query.executeQuery("SELECT count(*) FROM ledger_records")) {
                assertTrue(row.next());
                assertEquals(0, row.getLong(1));
            }
            accounting.launch(port);
            waitForStatus(esb, payment, "SUCCESS", null);
            assertPaid(billing, invoice, payment);
            var event = (ObjectNode) JSON.readTree((String) billing.scalar("""
                    SELECT payload::text FROM outbox_events WHERE aggregate_id=? AND event_type='PaymentRecorded.v1'
                    """, invoice));
            var data = event.required("data");
            String reference;
            try (var db = accounting.connect("legacy_accounting_runtime"); var query = db.prepareStatement("""
                    SELECT invoice_id,amount_vnd,paid_at,accepted_reference FROM ledger_records WHERE payment_id=?
                    """)) {
                query.setObject(1, payment);
                try (var row = query.executeQuery()) {
                    assertTrue(row.next());
                    assertEquals(invoice, row.getObject(1, UUID.class));
                    assertEquals(data.required("amountVnd").asLong(), row.getLong(2));
                    assertEquals(Instant.parse(data.required("paidAt").asString()),
                            row.getObject(3, OffsetDateTime.class).toInstant());
                    reference = row.getString(4);
                    assertFalse(row.next());
                }
            }
            assertEquals(reference, esb.scalar("SELECT remote_reference FROM integration_tasks WHERE resource_key=?",
                    payment.toString()));
            assertEquals(2L, esb.scalar("SELECT total_attempts FROM integration_tasks WHERE resource_key=?",
                    payment.toString()));
            esb.publish(PAYMENT, event);
            esb.awaitReceipt(event, "APPLIED");
            await("duplicate payment delivery drained", () -> esb.rabbit.depth(IntegrationIngressFixture.INGRESS) == 0);
            assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_tasks WHERE resource_key=?", payment.toString()));
            assertEquals(2L, esb.scalar("SELECT total_attempts FROM integration_tasks WHERE resource_key=?",
                    payment.toString()));
            try (var db = accounting.connect("legacy_accounting_runtime"); var sql = db.createStatement();
                 var row = sql.executeQuery("SELECT count(*) FROM ledger_records")) {
                assertTrue(row.next());
                assertEquals(1L, row.getLong(1));
            }
            assertPaid(billing, invoice, payment);
            System.out.println("AT-18/19/158 fault=ACCOUNTING_STOPPED committed=PAID recovered=SUCCESS ledgerRows=1");
        }
    }

    @Test
    void retriesByReadBackWhenSimulatorCommitsAndResponseIsLost() throws Exception {
        var submissions = new AtomicInteger();
        var reads = new AtomicInteger();
        try (var accounting = new AccountingSimulatorFixture(directory.resolve("accounting"));
             var esb = new IntegrationIngressFixture(Files.createDirectory(directory.resolve("integration")));
             var relay = HttpClient.newHttpClient()) {
            accounting.startDatabase();
            accounting.launch(0);
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/ws/accounting", request -> {
                try (request) {
                    String action = request.getRequestHeaders().getFirst("SOAPAction");
                    boolean submit = action.contains("SubmitPayment");
                    if (submit) submissions.incrementAndGet();
                    else reads.incrementAndGet();
                    var upstream = HttpRequest.newBuilder(accounting.endpoint()).timeout(Duration.ofSeconds(10))
                            .header("Content-Type", "text/xml; charset=UTF-8").header("SOAPAction", action)
                            .header("Authorization", request.getRequestHeaders().getFirst("Authorization"))
                            .POST(HttpRequest.BodyPublishers.ofByteArray(request.getRequestBody().readAllBytes())).build();
                    var reply = relay.send(upstream, HttpResponse.BodyHandlers.ofByteArray());
                    if (submit && reply.statusCode() == 200) return;
                    request.getResponseHeaders().set("Content-Type", "text/xml; charset=UTF-8");
                    request.sendResponseHeaders(reply.statusCode(), reply.body().length);
                    request.getResponseBody().write(reply.body());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
            try {
                esb.start();
                esb.launch(settings("http://127.0.0.1:" + server.getAddress().getPort() + "/ws/accounting",
                        accounting.passwordFile()));
                var event = paymentEvent();
                UUID payment = paymentId(event);
                esb.publish(PAYMENT, event);
                waitForStatus(esb, payment, "RETRYING", null);
                waitForStatus(esb, payment, "SUCCESS", null);
                assertEquals(1, submissions.get());
                assertEquals(2, reads.get());
                try (var db = accounting.connect("legacy_accounting_runtime"); var query = db.createStatement();
                     var result = query.executeQuery("SELECT accepted_reference FROM ledger_records")) {
                    assertTrue(result.next());
                    assertEquals(result.getString(1), esb.scalar(
                            "SELECT remote_reference FROM integration_tasks WHERE resource_key=?", payment.toString()));
                    assertFalse(result.next());
                }
                assertEquals(2L, esb.scalar("SELECT total_attempts FROM integration_tasks WHERE resource_key=?",
                        payment.toString()));
            } finally {
                server.stop(0);
            }
        }
    }

    @Test
    void rejectsUnverifiedRepliesAndClassifiesTypedFaultDespiteHttpStatus() throws Exception {
        var responses = new ConcurrentHashMap<UUID, Reply>();
        var submissions = new AtomicInteger();
        var receiptCheck = new AtomicReference<UUID>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ws/accounting", request -> {
            try (request) {
                String action = request.getRequestHeaders().getFirst("SOAPAction");
                boolean submit = action != null && action.contains("SubmitPayment");
                if (submit) submissions.incrementAndGet();
                String body = new String(request.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                var reply = responses.entrySet().stream().filter(entry -> body.contains(entry.getKey().toString()))
                        .map(Map.Entry::getValue).findFirst().orElse(new Reply(500, ""));
                UUID receiptPayment = receiptCheck.get();
                if (receiptPayment != null && body.contains(receiptPayment.toString())) {
                    if (submit) {
                        reply = new Reply(200, envelope("""
                                <SubmitPaymentResponse xmlns="%s"><paymentId>%s</paymentId>
                                <acceptedReference>ACC-different</acceptedReference><acceptedAt>%s</acceptedAt>
                                </SubmitPaymentResponse>
                                """.formatted(NS, receiptPayment, PAID_AT)));
                    } else if (submissions.get() == 0) {
                        reply = new Reply(200, status("<paymentId>" + receiptPayment
                                + "</paymentId><status>NOT_FOUND</status>"));
                    }
                }
                byte[] bytes = reply.xml().getBytes(StandardCharsets.UTF_8);
                request.getResponseHeaders().set("Content-Type", "text/xml; charset=UTF-8");
                request.sendResponseHeaders(reply.httpStatus(), bytes.length);
                request.getResponseBody().write(bytes);
            }
        });
        server.start();
        try (var accounting = new AccountingSimulatorFixture(directory.resolve("credentials"));
             var esb = new IntegrationIngressFixture(Files.createDirectory(directory.resolve("faults")))) {
            esb.start();
            esb.launch(settings("http://127.0.0.1:" + server.getAddress().getPort() + "/ws/accounting",
                    accounting.passwordFile()));
            var wrong = paymentEvent();
            var wrongId = paymentId(wrong);
            responses.put(wrongId, posted(wrong, UUID.randomUUID(), PAID_AT, 1_350_000));
            var incomplete = paymentEvent();
            var incompleteId = paymentId(incomplete);
            responses.put(incompleteId, new Reply(200, status("<paymentId>" + incompleteId +
                    "</paymentId><status>POSTED</status>")));
            var permanent = paymentEvent();
            responses.put(paymentId(permanent), fault(200, "SCHEMA_VALIDATION_FAILED"));
            var temporary = paymentEvent();
            responses.put(paymentId(temporary), fault(500, "TEMPORARY_UNAVAILABLE"));
            var conflict = paymentEvent();
            responses.put(paymentId(conflict), posted(conflict, paymentId(conflict), PAID_AT, 1_350_001));
            var drift = paymentEvent();
            responses.put(paymentId(drift), posted(drift, paymentId(drift), "2026-12-16T02:00:00.000001Z", 1_350_000));
            var unsafe = paymentEvent();
            responses.put(paymentId(unsafe), new Reply(200,
                    "<!DOCTYPE Envelope>" + posted(unsafe, paymentId(unsafe), PAID_AT, 1_350_000).xml()));
            for (var event : new ObjectNode[]{wrong, incomplete, permanent, temporary, conflict, drift, unsafe}) {
                esb.publish(PAYMENT, event);
            }
            waitForStatus(esb, wrongId, "FAILED_NONRETRYABLE", "ACCOUNTING_IDENTITY_CONFLICT");
            waitForStatus(esb, incompleteId, "RETRYING", "ACCOUNTING_INVALID_RESPONSE");
            waitForStatus(esb, paymentId(permanent), "FAILED_NONRETRYABLE", "SCHEMA_VALIDATION_FAILED");
            waitForStatus(esb, paymentId(temporary), "RETRYING", "TEMPORARY_UNAVAILABLE");
            waitForStatus(esb, paymentId(conflict), "FAILED_NONRETRYABLE", "IDEMPOTENCY_CONFLICT");
            waitForStatus(esb, paymentId(drift), "FAILED_NONRETRYABLE", "IDEMPOTENCY_CONFLICT");
            waitForStatus(esb, paymentId(unsafe), "RETRYING", "ACCOUNTING_INVALID_RESPONSE");
            assertEquals(0, submissions.get());
            assertEquals(1L, esb.scalar("""
                    SELECT count(*) FROM integration_audit
                    WHERE action='INTEGRATION_INTEGRITY_INCIDENT' AND reason='ACCOUNTING_IDENTITY_CONFLICT'
                    """));
            var inconsistentReceipt = paymentEvent();
            UUID receiptPayment = paymentId(inconsistentReceipt);
            responses.put(receiptPayment, posted(inconsistentReceipt, receiptPayment, PAID_AT, 1_350_000));
            receiptCheck.set(receiptPayment);
            esb.publish(PAYMENT, inconsistentReceipt);
            waitForStatus(esb, receiptPayment, "FAILED_NONRETRYABLE", "ACCOUNTING_ACCEPTANCE_CONFLICT");
            assertEquals(1, submissions.get());
        } finally {
            server.stop(0);
        }
    }

    private static void assertPaid(BillingInboxFixture billing, UUID invoice, UUID payment) throws Exception {
        assertEquals(1L, billing.scalar("""
                SELECT count(*) FROM invoices i JOIN payments p USING(invoice_id)
                WHERE i.invoice_id=? AND p.payment_id=? AND i.status='PAID'
                    AND i.paid_at=p.paid_at AND i.amount_vnd=p.amount_vnd
                """, invoice, payment));
        assertEquals(1L, billing.scalar("""
                SELECT count(*) FROM audit_records WHERE resource_id=? AND outcome='SUCCESS'
                """, invoice));
        assertEquals(1L, billing.scalar("""
                SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type='PaymentRecorded.v1'
                """, invoice));
    }

    private static ObjectNode paymentEvent() throws Exception {
        var event = IntegrationIngressFixture.event("payment-recorded");
        var invoice = UUID.randomUUID().toString();
        event.put("eventId", UUID.randomUUID().toString()).put("aggregateId", invoice);
        ((ObjectNode) event.required("data")).put("paymentId", UUID.randomUUID().toString()).put("invoiceId", invoice);
        return event;
    }

    private static UUID paymentId(ObjectNode event) {
        return UUID.fromString(event.required("data").required("paymentId").asString());
    }

    private static Reply posted(ObjectNode event, UUID payment, String paidAt, long amount) {
        return new Reply(200, status("""
                <paymentId>%s</paymentId><status>POSTED</status><invoiceId>%s</invoiceId>
                <amountVnd>%d</amountVnd><paidAt>%s</paidAt>
                <acceptedReference>ACC-original</acceptedReference><acceptedAt>%s</acceptedAt>
                """.formatted(payment, event.required("aggregateId").asString(), amount, paidAt, PAID_AT)));
    }

    private static String status(String fields) {
        return envelope("<GetPaymentStatusResponse xmlns=\"" + NS + "\">" + fields + "</GetPaymentStatusResponse>");
    }

    private static Reply fault(int status, String code) {
        return new Reply(status, envelope("""
                <s:Fault><faultcode>s:Client</faultcode><faultstring>Accounting fault</faultstring>
                <detail><AccountingFault xmlns="%s"><code>%s</code><message>Fixture fault</message></AccountingFault></detail>
                </s:Fault>
                """.formatted(NS, code)));
    }

    static Map<String, String> settings(String endpoint, Path password) {
        return Map.of("SDU_INTEGRATION_WORKER_ENABLED", "true", "SDU_ACCOUNTING_SOAP_URL", endpoint,
                "SDU_ACCOUNTING_SOAP_USER", AccountingSimulatorFixture.USER, "SDU_ACCOUNTING_SOAP_PASSWORD_FILE",
                password.toString());
    }

    static void waitForStatus(IntegrationIngressFixture esb, UUID payment, String status, String code)
            throws Exception {
        String resource = payment.toString();
        try {
            await("Accounting task " + status + " for " + resource, () ->
                    status.equals(esb.scalar("SELECT status FROM integration_tasks WHERE resource_key=?", resource)));
        } catch (AssertionError timeout) {
            var observed = esb.scalar("""
                    SELECT concat_ws('/',status,last_error_code,attempts)
                    FROM integration_tasks WHERE resource_key=?
                    """, resource);
            throw new AssertionError(timeout.getMessage() + ". Observed status/code/attempts: " + observed, timeout);
        }
        if (code != null) assertEquals(code, esb.scalar(
                "SELECT last_error_code FROM integration_tasks WHERE resource_key=?", resource));
        assertNotNull(esb.scalar("SELECT task_id FROM integration_tasks WHERE resource_key=?", resource));
    }

    private record Reply(int httpStatus, String xml) {}
}
