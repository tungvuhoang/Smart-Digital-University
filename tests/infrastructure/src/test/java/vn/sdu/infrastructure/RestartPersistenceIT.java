package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RestartPersistenceIT {
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir
    Path directory;

    @Test
    void retainsRowsAndMessages() throws Exception {
        try (var foundation = new FoundationCompose(directory)) {
            foundation.up();
            String proof = UUID.randomUUID().toString();
            String issuer = foundation.issuer();
            foundation.sql("CREATE TABLE s0_restart_probe (value uuid PRIMARY KEY)");
            foundation.sql("INSERT INTO s0_restart_probe(value) VALUES ('" + proof + "')");
            foundation.prepareBrokerProbe();
            String publish = """
                    {"properties":{"delivery_mode":2},"routing_key":"university.catalog.term-prepared.v1",
                    "payload":"%s","payload_encoding":"string"}
                    """.formatted(proof);
            assertTrue(JSON.readTree(foundation.brokerPost(
                    "/api/exchanges/sdu/sdu.domain.events.v1/publish", publish)).required("routed").asBoolean());

            foundation.restart();

            assertEquals(issuer, foundation.issuer());
            assertEquals(proof, foundation.sql("SELECT value FROM s0_restart_probe"));
            String delivery = foundation.brokerPost("/api/queues/sdu/sdu.enrollment.events.v1/get",
                    "{\"count\":1,\"ackmode\":\"ack_requeue_false\",\"encoding\":\"auto\"}");
            assertEquals(proof, JSON.readTree(delivery).required(0).required("payload").asString());
        }
    }

    @Test
    void s3RestartsDurableWorkAndLedgerWhileCoreRuns() throws Exception {
        try (var stack = new FoundationCompose(directory, null, true, true)) {
            stack.upS3();
            var student = stack.studentToken();
            var finance = stack.financeAdminToken();
            var system = stack.systemAdminToken();
            var profile = stack.request("GET", "/api/v1/me", student, null, Map.of());
            assertEquals(200, profile.statusCode());
            UUID studentId = UUID.fromString(JSON.readTree(profile.body()).required("studentId").asString());
            stack.verifyMapping("STUDENT", studentId, stack.moodleFixture().required("unenrolled").asLong(), system);
            String mappingQuery = "SELECT row_to_json(m) FROM external_mappings m WHERE internal_id='" + studentId + "'";
            String mapped = stack.ownerSql("integration", mappingQuery);
            assertTrue(!mapped.isBlank());

            UUID firstInvoice = issue(stack, studentId);
            String firstPayment = pay(stack, firstInvoice, finance);
            awaitStatus(stack, firstInvoice, finance, "SUCCESS");
            String firstLedger = ledger(stack, firstPayment);
            assertTrue(!firstLedger.isBlank());

            String esb = stack.instance("camel-esb");
            String billing = stack.instance("billing-service");
            stack.stop("legacy-accounting-soap");
            assertEquals(esb, stack.instance("camel-esb"));
            assertEquals(billing, stack.instance("billing-service"));
            UUID secondInvoice = issue(stack, studentId);
            String secondPayment = pay(stack, secondInvoice, finance);
            awaitStatus(stack, secondInvoice, finance, "RETRYING");
            assertEquals("PAID", stack.billingSql("SELECT status FROM invoices WHERE invoice_id='" + secondInvoice + "'"));
            assertTrue(stack.privateGet("camel-esb", "/actuator/health/readiness").matches("(?s)HTTP/1\\.[01] 200 .*"));
            BillingInboxFixture.await("Accounting dependency health", () -> stack.privateGet("camel-esb",
                    "/actuator/health/remotes").contains("DEGRADED"));
            assertTrue(metric(stack, "sdu.integration.retries") >= 1);
            assertTrue(metric(stack, "sdu.integration.tasks?tag=state:RETRYING") >= 1);
            assertTrue(metric(stack, "sdu.integration.sync.latency") >= 1);

            stack.stop("camel-esb");
            assertEquals(503, stack.status("GET", "/api/v1/integrations/tasks", system, null, null));
            assertEquals(200, stack.status("GET", "/api/v1/invoices/me", student, null, null));
            assertEquals(200, stack.status("GET", "/api/v1/registrations/me", student, null, null));
            String persisted = integrationProof(stack, secondPayment);
            assertTrue(persisted.contains("|RETRYING|"));

            stack.restart();
            assertEquals(mapped, stack.ownerSql("integration", mappingQuery));
            assertEquals(firstLedger, ledger(stack, firstPayment));
            awaitStatus(stack, secondInvoice, finance, "SUCCESS");
            String[] before = persisted.split("\\|", -1);
            String[] after = integrationProof(stack, secondPayment).split("\\|", -1);
            assertEquals(before[0], after[0], "Task identity");
            assertTrue(Long.parseLong(after[2]) > Long.parseLong(before[2]), "Retry debit advances from stored count");
            assertEquals(before[4], after[4], "Inbox event identity");
            assertEquals(before[5], after[5], "Desired version");
            assertTrue(Long.parseLong(after[6]) > Long.parseLong(before[6]), "Retained audit plus recovery");
            assertTrue(Long.parseLong(after[7]) > Long.parseLong(before[7]), "Retained outbox plus recovery");
            assertTrue(!ledger(stack, secondPayment).isBlank());
            assertEquals(firstLedger, ledger(stack, firstPayment));
            assertEquals("2", stack.ownerSql("legacy_accounting", "SELECT count(*) FROM ledger_records"));
            assertEquals(4d, metric(stack, "legacy-accounting-soap", "jdbc.connections.max"));
            esb = stack.instance("camel-esb");
            billing = stack.instance("billing-service");
            stack.stop("legacy-accounting-soap");
            stack.start("legacy-accounting-soap");
            assertEquals(esb, stack.instance("camel-esb"));
            assertEquals(billing, stack.instance("billing-service"));
            assertEquals(firstLedger, ledger(stack, firstPayment));
            System.out.println("S3 Compose runtime resource snapshot\n" + stack.runtimeResources());
            stack.assertNoSecretsInRuntimeLogs(student, finance, system);
            assertEquals("PAID", stack.billingSql("SELECT status FROM invoices WHERE invoice_id='" + secondInvoice + "'"));
            assertEquals("1", stack.ownerSql("integration", """
                    SELECT count(*) FROM integration_tasks t JOIN inbox_events i USING (event_id)
                    JOIN target_state s ON s.active_task_id=t.task_id
                    WHERE s.resource_key='%s' AND t.total_attempts>=2
                    """.formatted(secondPayment)));
        }
    }

    private static UUID issue(FoundationCompose stack, UUID student) throws Exception {
        UUID invoice = UUID.randomUUID(), term = UUID.randomUUID(), closure = UUID.randomUUID(), policy = UUID.randomUUID();
        stack.billingSql("""
                INSERT INTO billing_term_state(term_id,registration_status,registration_version,closure_id,
                    payment_due_at,lifecycle_data,snapshot_status)
                VALUES ('%2$s','CLOSED',4,'%3$s',clock_timestamp()+interval '1 day','{}','VERIFIED');
                INSERT INTO term_fee_policies(fee_policy_id,term_id,unit_price_vnd,currency,status,version,frozen_at)
                VALUES ('%4$s','%2$s',450000,'VND','FROZEN',1,clock_timestamp());
                INSERT INTO invoices(invoice_id,student_id,term_id,fee_policy_id,status,total_credits,
                    amount_vnd,currency,due_at,version)
                SELECT '%1$s','%5$s','%2$s','%4$s','DRAFT',0,0,'VND',payment_due_at,1
                FROM billing_term_state WHERE term_id='%2$s';
                INSERT INTO invoice_lines(invoice_line_id,invoice_id,registration_id,section_id,course_id,
                    course_code,credits,fee_policy_id,unit_price_vnd,line_amount_vnd)
                VALUES (gen_random_uuid(),'%1$s',gen_random_uuid(),gen_random_uuid(),gen_random_uuid(),
                    'COMPOSE',3,'%4$s',450000,1350000);
                UPDATE invoices SET closure_id='%3$s',status='ISSUED',version=2,issued_at=clock_timestamp(),
                    total_credits=3,amount_vnd=1350000 WHERE invoice_id='%1$s';
                """.formatted(invoice, term, closure, policy, student));
        return invoice;
    }

    private static String pay(FoundationCompose stack, UUID invoice, String token) throws Exception {
        var response = stack.request("POST", "/api/v1/invoices/" + invoice + "/simulate-payment", token, "{}",
                Map.of("Idempotency-Key", UUID.randomUUID().toString()));
        assertEquals(201, response.statusCode(), response::body);
        return UUID.fromString(JSON.readTree(response.body()).required("paymentId").asString()).toString();
    }

    private static void awaitStatus(FoundationCompose stack, UUID invoice, String token, String status) throws Exception {
        BillingInboxFixture.await("invoice integration " + status, () -> {
            var reply = stack.request("GET", "/api/v1/invoices/" + invoice + "/sync-status", token, null, Map.of());
            return reply.statusCode() == 200 && status.equals(JSON.readTree(reply.body()).required("syncStatus").asString());
        });
    }

    private static String ledger(FoundationCompose stack, String payment) throws Exception {
        return stack.ownerSql("legacy_accounting", "SELECT row_to_json(l) FROM ledger_records l WHERE payment_id='" + payment + "'");
    }

    private static double metric(FoundationCompose stack, String metric) throws Exception {
        return metric(stack, "camel-esb", metric);
    }

    private static double metric(FoundationCompose stack, String service, String metric) throws Exception {
        var response = stack.privateGet(service, "/actuator/metrics/" + metric);
        var parts = response.split("\\r?\\n\\r?\\n", 2);
        assertTrue(parts[0].matches("(?s)HTTP/1\\.[01] 200 .*"), () -> parts[0]);
        return JSON.readTree(parts[1]).required("measurements").required(0).required("value").asDouble();
    }

    private static String integrationProof(FoundationCompose stack, String payment) throws Exception {
        return stack.ownerSql("integration", """
                SELECT concat_ws('|',t.task_id,t.status,t.total_attempts,t.next_attempt_at,i.event_id,
                    s.desired_version,count(DISTINCT a.audit_id),count(DISTINCT o.event_id))
                FROM integration_tasks t JOIN inbox_events i USING (event_id)
                JOIN target_state s ON s.active_task_id=t.task_id
                JOIN integration_audit a ON a.task_id=t.task_id
                JOIN outbox_events o ON o.aggregate_id=s.target_state_id
                WHERE s.resource_key='%s' GROUP BY t.task_id,i.event_id,s.target_state_id
                """.formatted(payment));
    }
}
