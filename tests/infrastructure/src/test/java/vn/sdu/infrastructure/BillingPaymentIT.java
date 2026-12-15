package vn.sdu.infrastructure;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;
import static vn.sdu.infrastructure.BillingReadIT.expect;

class BillingPaymentIT {
    private static final String PAYMENT = "PaymentRecorded.v1";
    private static final String ROUTING_KEY = "university.billing.payment-recorded.v1";
    private static final String ANALYTICS = "sdu.analytics.events.v1";
    private static final String OVERDUE = "2026-12-05T03:00:00Z";
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @TempDir static Path temp;
    private static BillingInboxFixture fixture;
    private static URI billing;
    private static String finance;

    @BeforeAll
    static void start() throws Exception {
        fixture = new BillingInboxFixture(temp);
        var realm = JSON.readTree(Path.of(System.getProperty("sdu.repository.root"), "infra/keycloak/sdu-realm.json").toFile());
        var academic = realm.required("users").valueStream()
                .filter(user -> "sdu-test-academic-admin".equals(user.path("username").asString())).findFirst().orElseThrow();
        ((ArrayNode) academic.required("realmRoles")).add("FINANCE_ADMIN");
        var realmPath = temp.resolve("payment-realm.json");
        JSON.writeValue(realmPath.toFile(), realm);
        fixture.start(realmPath);
        billing = fixture.apps.launch("billing", Map.of()).origin();
        finance = fixture.apps.foundation().financeAdminToken();
    }

    @AfterAll
    static void stop() throws Exception {
        if (fixture != null) fixture.close();
    }

    @Test
    void checksAuthenticationRoleBodyHeaderAndInvoiceState() throws Exception {
        UUID issued = invoice("ISSUED");
        String key = UUID.randomUUID().toString();
        error(pay(billing, issued, null, key, "{}"), 401, "UNAUTHENTICATED");
        error(pay(billing, issued, "invalid", key, "{}"), 401, "INVALID_TOKEN");
        error(pay(billing, issued, fixture.apps.foundation().studentToken(), key, "{}"), 403, "FORBIDDEN");
        error(pay(billing, issued, finance, null, "{}"), 400, "MISSING_IDEMPOTENCY_KEY");
        for (String invalid : List.of("", "  ", "A/a", "a b", "a".repeat(129))) {
            error(pay(billing, issued, finance, invalid, "{}"), 400, "INVALID_REQUEST");
        }
        for (String invalid : List.of("{\"amountVnd\":1}", "{\"studentId\":null}", "null", "{} {}", "")) {
            error(pay(billing, issued, finance, key, invalid), 400, "INVALID_REQUEST");
        }
        error(pay(billing, UUID.randomUUID(), finance, key, "{}"), 404, "RESOURCE_NOT_FOUND");
        for (String state : List.of("DRAFT", "VOID")) {
            UUID invoice = invoice(state);
            error(pay(billing, invoice, finance, key, "{}"), 409, "INVOICE_NOT_ISSUED");
            assertNoEffects(invoice, state);
        }
        assertNoEffects(issued, "ISSUED");
    }

    @Test
    void paysOverdueInvoiceAndReplaysOriginalResponseWhileKeepingIssuedFieldsAndEvent() throws Exception {
        UUID invoice = invoice("ISSUED");
        var originalFields = financialFields(invoice);
        String key = "A".repeat(128);
        UUID correlation = UUID.randomUUID();
        var first = pay(billing, invoice, finance, key, " { } ", correlation);
        var value = expect(first, 201);
        UUID payment = id(value, "paymentId");
        assertEquals(invoice, id(value, "invoiceId"));
        assertEquals("PAID", value.required("status").asString());
        assertEquals("PENDING", value.required("externalSyncStatus").asString());
        assertEquals("VND", value.required("currency").asString());
        assertEquals("SIMULATED", value.required("paymentMethod").asString());
        assertEquals(1_350_000, value.required("amountVnd").asLong());
        assertTrue(Instant.parse(value.required("paidAt").asString()).isAfter(Instant.parse(OVERDUE)));
        var retry = pay(billing, invoice, finance, key, "{}");
        assertEquals(first.statusCode(), retry.statusCode());
        assertEquals(first.body(), retry.body());
        assertEquals(first.headers().firstValue("Content-Type"), retry.headers().firstValue("Content-Type"));
        error(pay(billing, invoice, finance, "a".repeat(128), "{}"), 409, "PAYMENT_ALREADY_RECORDED");
        assertEquals(originalFields, financialFields(invoice));
        assertPaid(invoice, payment);
        var event = event(invoice);
        var contract = Path.of(System.getProperty("sdu.repository.root"), "contracts/json-schema/payment-recorded-v1.json");
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(JSON.readTree(contract.toFile()));
        var errors = schema.validate(event.toString(), InputFormat.JSON);
        assertTrue(errors.isEmpty(), errors::toString);
        assertEquals(correlation, id(event, "correlationId"));
        assertEquals(invoice, id(event, "aggregateId"));
        assertEquals(3, event.required("aggregateVersion").asLong());
        var data = event.required("data");
        assertEquals(payment, id(data, "paymentId"));
        assertEquals(invoice, id(data, "invoiceId"));
        assertEquals(value.required("paidAt"), data.required("paidAt"));
        assertEquals(value.required("paidAt"), event.required("occurredAt"));
        assertEquals(value.required("amountVnd"), data.required("amountVnd"));
        assertEquals(3, data.required("totalCredits").asInt());
        assertEquals(3, data.required("invoiceVersion").asLong());
        assertEquals(1, fixture.number("""
                SELECT count(*) FROM invoices WHERE invoice_id=? AND student_id=? AND term_id=?
                    AND closure_id=? AND fee_policy_id=? AND issued_at=? AND due_at=?
                """, invoice, id(data, "studentId"), id(data, "termId"), id(data, "closureId"),
                id(data, "feePolicyId"), OffsetDateTime.parse(data.required("issuedAt").asString()),
                OffsetDateTime.parse(data.required("dueAt").asString())));
        assertEquals(1, fixture.number("""
                SELECT count(*) FROM audit_records WHERE resource_id=? AND correlation_id=?
                    AND actor_issuer=? AND actor_subject=? AND outcome='SUCCESS'
                """, invoice, correlation, principal(finance).required("iss").asString(),
                principal(finance).required("sub").asString()));
        // Only {} is valid today. Use a retained incompatible fingerprint to exercise the mismatch branch.
        fixture.execute("UPDATE idempotency_requests SET request_hash=? WHERE resource_id=?", "0".repeat(64), payment);
        error(pay(billing, invoice, finance, key, "{}"), 409, "IDEMPOTENCY_KEY_REUSED");
        assertPaid(invoice, payment);
    }

    @Test
    void returnsOriginalPaymentWhenTheCommittedHttpResponseIsLost() throws Exception {
        UUID invoice = invoice("ISSUED");
        String key = UUID.randomUUID().toString();
        var captured = new CompletableFuture<HttpResponse<String>>();
        var proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        proxy.createContext(path(invoice), exchange -> {
            try (exchange) {
                String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                String authorization = exchange.getRequestHeaders().getFirst("Authorization");
                var response = pay(billing, invoice, authorization.substring("Bearer ".length()),
                        exchange.getRequestHeaders().getFirst("Idempotency-Key"), requestBody);
                captured.complete(response);
            } catch (Exception failure) {
                captured.completeExceptionally(failure);
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            }
        });
        proxy.start();
        try {
            var upstream = URI.create("http://127.0.0.1:" + proxy.getAddress().getPort());
            assertThrows(IOException.class, () -> pay(upstream, invoice, finance, key, "{}"));
            var original = captured.get(10, TimeUnit.SECONDS);
            UUID payment = id(expect(original, 201), "paymentId");
            assertPaid(invoice, payment);
            var originalEvent = event(invoice);

            var replay = pay(billing, invoice, finance, key, "{}");
            assertEquals(original.statusCode(), replay.statusCode());
            assertEquals(original.body(), replay.body());
            assertEquals(original.headers().firstValue("Content-Type"), replay.headers().firstValue("Content-Type"));
            assertEquals(originalEvent, event(invoice));
            assertPaid(invoice, payment);
        } finally {
            proxy.stop(0);
        }
    }

    @Test
    void boundsSameKeyWaitAndAllowsReclaimAfterRollback() throws Exception {
        UUID invoice = invoice("ISSUED");
        String key = UUID.randomUUID().toString();
        JsonNode principal = principal(finance);
        try (var db = fixture.apps.connection("billing")) {
            db.setAutoCommit(false);
            try (var claim = db.prepareStatement("""
                    INSERT INTO idempotency_requests(request_id,principal_issuer,principal_subject,http_method,
                        resource_path,idempotency_key,request_hash) VALUES (?,?,?,'POST',?,?,?)
                    """)) {
                claim.setObject(1, UUID.randomUUID());
                claim.setString(2, principal.required("iss").asString());
                claim.setString(3, principal.required("sub").asString());
                claim.setString(4, path(invoice));
                claim.setString(5, key);
                claim.setString(6, "0".repeat(64));
                claim.executeUpdate();
            }
            long started = System.nanoTime();
            error(pay(billing, invoice, finance, key, "{}"), 409, "REQUEST_IN_PROGRESS");
            assertTrue(Duration.ofNanos(System.nanoTime() - started).compareTo(Duration.ofSeconds(5)) < 0);
            db.rollback();
        }
        var response = expect(pay(billing, invoice, finance, key, "{}"), 201);
        assertPaid(invoice, id(response, "paymentId"));
    }

    @Test
    void concurrentSameIdentityReplaysAndDifferentAdminsCreateOnlyOnePayment() throws Exception {
        UUID same = invoice("ISSUED");
        var replays = race(same, finance, "same-key", "same-key");
        var paid = expect(replays.getFirst(), 201);
        assertEquals(replays.getFirst().body(), replays.getLast().body());
        expect(replays.getLast(), 201);
        assertPaid(same, id(paid, "paymentId"));

        UUID distinct = invoice("ISSUED");
        String other = fixture.apps.foundation().academicAdminToken();
        assertNotEquals(principal(finance).required("sub"), principal(other).required("sub"));
        var competing = race(distinct, other, "first-key", "second-key");
        var winner = competing.stream().filter(response -> response.statusCode() == 201).findFirst().orElseThrow();
        var loser = competing.stream().filter(response -> response != winner).findFirst().orElseThrow();
        error(loser, 409, "PAYMENT_ALREADY_RECORDED");
        assertPaid(distinct, id(expect(winner, 201), "paymentId"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"audit_records", "outbox_events"})
    void rollsBackEveryEffectWhenAuditOrOutboxFails(String table) throws Exception {
        UUID invoice = invoice("ISSUED");
        var before = financialFields(invoice);
        String key = UUID.randomUUID().toString();
        fixture.execute("""
                CREATE FUNCTION fail_payment_insert() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'injected payment transaction failure'; END $$;
                """);
        fixture.execute("CREATE TRIGGER fail_payment_insert BEFORE INSERT ON " + table
                + " FOR EACH ROW EXECUTE FUNCTION fail_payment_insert()");
        try {
            error(pay(billing, invoice, finance, key, "{}"), 500, "INTERNAL_ERROR");
            assertNoEffects(invoice, "ISSUED");
            assertEquals(before, financialFields(invoice));
        } finally {
            fixture.execute("DROP TRIGGER fail_payment_insert ON " + table);
            fixture.execute("DROP FUNCTION fail_payment_insert()");
        }
        var response = expect(pay(billing, invoice, finance, key, "{}"), 201);
        assertPaid(invoice, id(response, "paymentId"));
    }

    @Test
    void recoversIdenticalPaymentEventAfterRabbitRestart() throws Exception {
        UUID invoice = invoice("ISSUED");
        String key = UUID.randomUUID().toString();
        JsonNode retained;
        fixture.rabbit.pause();
        try {
            var response = expect(pay(billing, invoice, finance, key, "{}"), 201);
            assertPaid(invoice, id(response, "paymentId"));
            retained = event(invoice);
            assertEquals("PENDING", fixture.scalar("SELECT status FROM outbox_events WHERE aggregate_id=?", invoice));
        } finally {
            fixture.rabbit.resume();
        }
        try (var publisher = fixture.apps.launch("billing", publisherEnvironment())) {
            UUID eventId = id(retained, "eventId");
            await("payment archive and delivery", () -> "PUBLISHED".equals(fixture.scalar(
                    "SELECT status FROM outbox_events WHERE event_id=?", eventId)));
            assertEquals(retained, event(invoice));
            try (var connection = fixture.rabbit.connect(); var channel = connection.createChannel()) {
                // The same worker may publish events from preceding tests. Select and ACK by persisted event ID.
                boolean received = false;
                for (var message = channel.basicGet(ANALYTICS, false); message != null;
                        message = channel.basicGet(ANALYTICS, false)) {
                    if (eventId.toString().equals(message.getProps().getMessageId())) {
                        assertFalse(received);
                        assertEquals(ROUTING_KEY, message.getEnvelope().getRoutingKey());
                        assertEquals(retained, JSON.readTree(message.getBody()));
                        received = true;
                    }
                    channel.basicAck(message.getEnvelope().getDeliveryTag(), false);
                }
                assertTrue(received);
            }
            expect(pay(publisher.origin(), invoice, finance, key, "{}"), 201);
            assertPaid(invoice, id(retained.required("data"), "paymentId"));
        }
    }

    static HttpResponse<String> pay(URI origin, UUID invoice, String token, String key, String body) throws Exception {
        return pay(origin, invoice, token, key, body, UUID.randomUUID());
    }

    private static HttpResponse<String> pay(URI origin, UUID invoice, String token, String key,
            String body, UUID correlation) throws Exception {
        var builder = HttpRequest.newBuilder(origin.resolve(path(invoice))).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json").header("X-Correlation-Id", correlation.toString());
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (key != null) builder.header("Idempotency-Key", key);
        return HTTP.send(builder.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static List<HttpResponse<String>> race(UUID invoice, String secondActor, String key1, String key2) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = threads.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return pay(billing, invoice, finance, key1, "{}");
            });
            var second = threads.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return pay(billing, invoice, secondActor, key2, "{}");
            });
            return List.of(first.get(12, TimeUnit.SECONDS), second.get(12, TimeUnit.SECONDS));
        }
    }

    private static UUID invoice(String status) throws Exception {
        UUID invoice = UUID.randomUUID();
        try (var db = fixture.apps.connection("billing")) {
            BillingPaymentSchemaIT.seedInvoice(db, invoice, UUID.randomUUID(), UUID.randomUUID(), status, OVERDUE);
        }
        return invoice;
    }

    private static Object financialFields(UUID invoice) throws Exception {
        return fixture.scalar("""
                SELECT jsonb_build_object('invoice',to_jsonb(i)-ARRAY['status','version','updated_at','paid_at'],
                    'lines',(SELECT jsonb_agg(to_jsonb(l) ORDER BY l.invoice_line_id)
                        FROM invoice_lines l WHERE l.invoice_id=i.invoice_id))::text
                FROM invoices i WHERE i.invoice_id=?
                """, invoice);
    }

    private static JsonNode event(UUID invoice) throws Exception {
        var payload = fixture.scalar("SELECT payload::text FROM outbox_events WHERE aggregate_id=? AND event_type=?", invoice, PAYMENT);
        return JSON.readTree(assertInstanceOf(String.class, payload));
    }

    private static void assertPaid(UUID invoice, UUID payment) throws Exception {
        assertEquals(1, fixture.number("""
                SELECT count(*) FROM invoices i JOIN payments p USING(invoice_id)
                WHERE i.invoice_id=? AND p.payment_id=? AND i.status='PAID' AND i.version=3
                    AND i.paid_at=p.paid_at AND i.updated_at=p.paid_at AND i.amount_vnd=p.amount_vnd
                    AND i.student_id=p.student_id AND i.term_id=p.term_id
                """, invoice, payment));
        assertEquals(1, fixture.number("SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type=?", invoice, PAYMENT));
        assertEquals(1, fixture.number("""
                SELECT count(*) FROM idempotency_requests
                WHERE resource_id=? AND response_status=201 AND response_body->>'paymentId'=? AND expires_at IS NULL
                """, payment, payment.toString()));
        assertEquals(1, fixture.number("SELECT count(*) FROM audit_records WHERE resource_id=? AND outcome='SUCCESS'", invoice));
    }

    private static void assertNoEffects(UUID invoice, String state) throws Exception {
        assertEquals(state, fixture.scalar("SELECT status FROM invoices WHERE invoice_id=?", invoice));
        assertEquals(0, fixture.number("SELECT count(*) FROM payments WHERE invoice_id=?", invoice));
        assertEquals(0, fixture.number("SELECT count(*) FROM outbox_events WHERE aggregate_id=?", invoice));
        assertEquals(0, fixture.number("SELECT count(*) FROM idempotency_requests WHERE resource_path=?", path(invoice)));
        assertEquals(0, fixture.number("SELECT count(*) FROM audit_records WHERE resource_id=? AND outcome='SUCCESS'", invoice));
    }

    private static Map<String, String> publisherEnvironment() {
        var env = fixture.rabbit.environment("billing");
        env.put("SDU_BILLING_OUTBOX_ENABLED", "true");
        return env;
    }

    static JsonNode principal(String jwt) {
        return JSON.readTree(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]));
    }

    private static String path(UUID invoice) {
        return "/api/v1/invoices/" + invoice + "/simulate-payment";
    }

    private static void error(HttpResponse<String> response, int httpStatus, String code) {
        assertEquals(code, expect(response, httpStatus).required("code").asString());
    }
}
