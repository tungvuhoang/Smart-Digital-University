package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.AnalyticsInboxIT.*;
import static vn.sdu.infrastructure.BillingReadIT.expect;
import static vn.sdu.infrastructure.BillingReadIT.get;

class AnalyticsGatewayIT {
    @TempDir Path directory;

    @Test
    void appliesRolesAndKeepsLatestIntegrationEffectAfterStaleDelivery() throws Exception {
        try (var fixture = new BillingInboxFixture(directory)) {
            fixture.start();
            var apps = fixture.apps;
            apps.migrateAnalytics();
            var env = new HashMap<>(fixture.rabbit.environment("analytics"));
            env.put("SDU_ANALYTICS_INBOX_ENABLED", "true");
            var analytics = apps.launch("analytics", env);
            var routes = new HashMap<String, String>();
            for (String service : new String[]{"STUDENT", "CATALOG", "ENROLLMENT", "BILLING", "ANALYTICS"}) {
                routes.put("SDU_GATEWAY_" + service + "_BASE_URL", analytics.origin().toString());
            }
            var gateway = apps.launchGateway(routes).origin();
            String system = apps.foundation().systemAdminToken();
            String academic = apps.foundation().academicAdminToken();
            String finance = apps.foundation().financeAdminToken();
            UUID term = UUID.randomUUID();
            String dashboard = "/api/v1/dashboard?termId=" + term;
            String alerts = "/api/v1/alerts?termId=" + term;
            assertEquals(401, get(gateway, dashboard, null).statusCode());
            assertEquals(403, get(gateway, alerts, apps.foundation().studentToken()).statusCode());
            assertEquals(403, get(gateway, "/internal/v1/analytics", system).statusCode());

            Instant open = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);
            var lifecycle = BillingInboxFixture.lifecycle(term, UUID.randomUUID(), false, 2, 375299968947541L);
            lifecycle.put("registrationOpenAt", open.toString()).put("readyAt", open.toString())
                    .put("openedAt", open.toString()).put("registrationCloseAt", open.plusSeconds(3600).toString())
                    .put("paymentDueAt", open.plusSeconds(7200).toString());
            var opened = BillingInboxFixture.event(BillingInboxFixture.OPEN, lifecycle).put("occurredAt", open.toString());
            fixture.publish(opened);
            var failed = IntegrationProjectionIT.state(event("integration-status-changed-v1"),
                    4, 1, "FAILED", "IDEMPOTENCY_CONFLICT");
            failed.withObject("/data").put("termId", term.toString());
            var success = IntegrationProjectionIT.state(failed, 5, 1, "SUCCESS", null);
            send(fixture, failed, "integration.status-changed");
            send(fixture, success, "integration.status-changed");
            String filtered = alerts + "&ruleCode=INTEGRATION_FAILURE&status=RESOLVED&size=1";
            BillingInboxFixture.await("resolved alert through Gateway", () ->
                    expect(get(gateway, filtered, system), 200).required("totalElements").asLong() == 1);
            var bootstrapping = expect(get(gateway, dashboard, system), 200);
            assertEquals("INCOMPLETE", bootstrapping.required("freshnessStatus").asString());
            assertFalse(bootstrapping.has("integration"));
            try (var owner = apps.connection("analytics"); var sql = owner.createStatement()) {
                sql.execute("""
                        INSERT INTO analytics_baseline
                            (cut_at, inventory_digest, actor, audit_reference, topology, reconciliation)
                        VALUES (statement_timestamp(), repeat('a', 64), 'api-fixture', 'AT-141',
                            '{"fixture":true}', '{"fixture":true}');
                        INSERT INTO analytics_operational_sample
                            (observed_at, valid, ready_depth, unacked_depth, last_verified_empty_at)
                        VALUES (statement_timestamp(), true, 0, 0, statement_timestamp());
                        """);
            }
            var before = expect(get(gateway, filtered, system), 200).required("items").required(0);
            assertEquals(4, before.at("/evidence/statusVersion").asLong());
            assertEquals(0, expect(get(gateway, filtered, finance), 200).required("totalElements").asLong());
            assertEquals(0, expect(get(gateway, alerts + "&page=1&size=1", system), 200).required("items").size());

            var stale = failed.deepCopy().put("eventId", UUID.randomUUID().toString());
            send(fixture, stale, "integration.status-changed");
            BillingInboxFixture.await("stale receipt", () -> "IGNORED_STALE".equals(apps.scalar("analytics",
                    "SELECT (SELECT outcome FROM inbox_events WHERE event_id=?)", stale.required("eventId").asString())));
            assertEquals(before, expect(get(gateway, filtered, system), 200).required("items").required(0));
            var section = expect(get(gateway, dashboard, system), 200);
            assertFalse(section.has("financial"));
            assertFalse(section.has("academic"));
            assertEquals("FRESH", section.required("freshnessStatus").asString());
            assertFalse(section.required("snapshotComplete").asBoolean());
            assertEquals(0, section.at("/integration/failedTasks").longValue());
            assertTrue(section.at("/integration/failedTasks").isIntegralNumber());
            assertEquals(1, section.at("/integration/successfulTasks").longValue());
            assertFalse(expect(get(gateway, dashboard, academic), 200).has("integration"));
            assertEquals(0, expect(get(gateway, dashboard, academic), 200)
                    .at("/academic/activeRegistrations").longValue());
            try (var owner = apps.connection("analytics"); var sql = owner.createStatement()) {
                sql.execute("""
                        UPDATE analytics_operational_sample SET
                            observed_at=statement_timestamp()-interval '61 seconds',
                            last_verified_empty_at=statement_timestamp()-interval '61 seconds'
                        """);
                assertEquals("STALE", expect(get(gateway, dashboard, system), 200).required("freshnessStatus").asString());
                sql.execute("""
                        UPDATE analytics_operational_sample SET observed_at=statement_timestamp(),
                            unacked_depth=1,last_verified_empty_at=statement_timestamp()-interval '60 seconds'
                        """);
                assertEquals("STALE", expect(get(gateway, dashboard, system), 200).required("freshnessStatus").asString());
                sql.execute("""
                        UPDATE analytics_operational_sample SET
                            observed_at=statement_timestamp(), last_verified_empty_at=statement_timestamp(),unacked_depth=0
                        """);
                assertEquals("FRESH", expect(get(gateway, dashboard, system), 200).required("freshnessStatus").asString());
            }

            UUID billedTerm = UUID.randomUUID();
            var closed = BillingInboxFixture.lifecycle(billedTerm, UUID.randomUUID(), true, 3, 375299968947541L);
            fixture.publish(BillingInboxFixture.event(BillingInboxFixture.CLOSED, closed));
            var first = invoice(fixture, closed, 24);
            var second = invoice(fixture, closed, 1);
            var unrelated = BillingInboxFixture.lifecycle(UUID.randomUUID(), UUID.randomUUID(), true, 3, 375299968947541L);
            invoice(fixture, unrelated, 1);
            String billingDashboard = "/api/v1/dashboard?termId=" + billedTerm;
            BillingInboxFixture.await("exact issued total through Gateway", () ->
                    "9382499223688525".equals(expect(get(gateway, billingDashboard, finance), 200)
                            .at("/financial/issuedAmountVnd").asString("")));
            var financial = expect(get(gateway, billingDashboard, finance), 200).required("financial");
            assertEquals(2, financial.required("issuedInvoices").asLong());
            assertTrue(financial.required("issuedAmountVnd").isString());
            assertEquals("0", financial.required("paidAmountVnd").asString());
            payment(fixture, first);
            payment(fixture, second);
            BillingInboxFixture.await("exact paid total through Gateway", () ->
                    "9382499223688525".equals(expect(get(gateway, billingDashboard, finance), 200)
                            .at("/financial/paidAmountVnd").asString("")));
            var paid = expect(get(gateway, billingDashboard, finance), 200).required("financial");
            assertEquals(2, paid.required("issuedInvoices").asLong());
            assertEquals(2, paid.required("paidInvoices").asLong());
            assertEquals(0, paid.required("overdueInvoices").asLong());
        }
    }

    private static ObjectNode invoice(BillingInboxFixture fixture, ObjectNode closed, int credits) throws Exception {
        String issuedAt = Instant.parse(closed.required("closedAt").asString()).plusSeconds(60).toString();
        var invoice = event("invoice-issued-v1").put("eventId", UUID.randomUUID().toString())
                .put("aggregateId", UUID.randomUUID().toString()).put("occurredAt", issuedAt);
        invoice.withObject("/data").put("invoiceId", invoice.required("aggregateId").asString())
                .put("studentId", UUID.randomUUID().toString())
                .put("termId", closed.required("termId").asString())
                .put("closureId", closed.required("closureId").asString())
                .put("feePolicyId", closed.required("feePolicyId").asString())
                .put("dueAt", closed.required("paymentDueAt").asString()).put("issuedAt", issuedAt)
                .put("totalCredits", credits).put("amountVnd", Math.multiplyExact(375299968947541L, credits));
        send(fixture, invoice, "billing.invoice-issued");
        return invoice;
    }

    private static void payment(BillingInboxFixture fixture, ObjectNode invoice) throws Exception {
        var data = invoice.withObject("/data").deepCopy();
        String paidAt = Instant.parse(data.required("issuedAt").asString()).plusSeconds(60).toString();
        data.put("status", "PAID").put("paidAt", paidAt).put("paymentId", UUID.randomUUID().toString())
                .put("invoiceVersion", 3).put("paymentMethod", "SIMULATED");
        var payment = event("payment-recorded-v1").put("eventId", UUID.randomUUID().toString())
                .put("aggregateId", invoice.required("aggregateId").asString()).put("occurredAt", paidAt);
        payment.set("data", data);
        send(fixture, payment, "billing.payment-recorded");
    }

    private static void send(BillingInboxFixture fixture, ObjectNode event, String route) throws Exception {
        try (var connection = fixture.rabbit.connect(); var channel = connection.createChannel()) {
            fixture.rabbit.replay(channel, "university." + route + ".v1", properties(event), JSON.writeValueAsBytes(event));
        }
    }
}
