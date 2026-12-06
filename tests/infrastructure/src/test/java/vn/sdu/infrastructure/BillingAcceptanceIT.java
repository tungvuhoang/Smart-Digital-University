package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingGatewayIT.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;
import static vn.sdu.infrastructure.BillingMessagingRecoveryIT.metric;
import static vn.sdu.infrastructure.BillingMessagingRecoveryIT.metrics;

class BillingAcceptanceIT {
    @TempDir Path directory;

    @Test
    void realCancellationClosureIssuanceVoidAndPayment() throws Exception {
        try (var stack = new FoundationCompose(directory, null, true)) {
            stack.upS1();
            String academic = stack.academicAdminToken();
            String finance = stack.financeAdminToken();
            String owner = stack.studentToken();
            String canceller = stack.studentToken("sdu-test-student-002");
            var term = openTerm(stack, academic, 50);
            String submit = term.path() + "/finalize-invoices";
            String status = term.path() + "/finalization-status";
            expect(stack.request("POST", submit, finance, "{}", Map.of()), 409, "TERM_NOT_CLOSED");
            String active = register(stack, term, owner);
            String cancelled = register(stack, term, canceller);
            await("both student DRAFTs", () -> invoicePage(stack, term, owner).at("/items/0/status").asString().equals("DRAFT")
                    && invoicePage(stack, term, canceller).at("/items/0/status").asString().equals("DRAFT"));
            JsonNode draft = invoicePage(stack, term, canceller).at("/items/0");
            String cancellingStudent = draft.required("studentId").asString();
            assertEquals(cancelled, draft.at("/lines/0/registrationId").asString());
            assertEquals(3, draft.required("totalCredits").asInt());
            assertEquals(1_350_000, draft.required("amountVnd").asLong());
            assertEquals("2", seats(stack, term));
            assertEquals("3", credits(stack, term, cancellingStudent));
            String voidId = draft.required("invoiceId").asString();
            expect(stack.request("POST", paymentPath(voidId), finance, "{}", key()), 409, "INVOICE_NOT_ISSUED");
            String cancel = "/api/v1/registrations/" + cancelled;
            assertEquals(204, stack.status("DELETE", cancel, canceller, null, null));
            assertEquals(204, stack.status("DELETE", cancel, canceller, null, null));
            assertEquals("1", seats(stack, term));
            assertEquals("0", credits(stack, term, cancellingStudent));
            assertEquals("1", stack.enrollmentSql("""
                    SELECT count(*) FROM outbox_events WHERE aggregate_id='%s' AND event_type='EnrollmentCancelled.v1'
                    """.formatted(cancelled)));
            await("empty DRAFT from the actual Cancel delivered to Billing", () -> "1".equals(stack.billingSql("""
                    SELECT count(*) FROM inbox_events WHERE aggregate_id='%s'
                        AND event_type='EnrollmentCancelled.v1' AND outcome='APPLIED'
                    """.formatted(cancelled))));
            JsonNode empty = invoicePage(stack, term, canceller).at("/items/0");
            assertEquals(voidId, empty.required("invoiceId").asString());
            assertEquals(draft.required("version").asLong() + 1, empty.required("version").asLong());
            assertPayable(empty, "DRAFT", 0, 0, 0);

            awaitClosed(stack, term, academic);
            String correlation = UUID.randomUUID().toString();
            var accepted = expectJson(stack.request("POST", submit, finance, "{}", Map.of("X-Correlation-Id", correlation)), 202);
            var repeated = expectJson(stack.request("POST", submit, finance, "{}", Map.of()), 202);
            String closure = accepted.required("closureId").asString();
            String runId = accepted.required("runId").asString();
            assertEquals(accepted.required("runId"), repeated.required("runId"));
            assertEquals(accepted.required("closureId"), repeated.required("closureId"));
            await("Billing completed issuance and VOID", () -> "SUCCESS".equals(expectJson(
                    stack.request("GET", status, finance, null, Map.of()), 200).required("status").asString()));
            var completed = expectJson(stack.request("GET", status, finance, null, Map.of()), 200);
            for (String field : List.of("expectedRegistrationCount", "loadedRegistrationCount", "issuedInvoiceCount", "voidInvoiceCount")) {
                assertEquals(1, completed.required(field).asInt(), field);
            }
            assertFalse(completed.required("completedAt").isNull());
            assertEquals("VERIFIED", stack.billingSql("""
                    SELECT snapshot_status FROM billing_term_state WHERE term_id='%s'
                    """.formatted(term.id())));
            assertEquals(closure + ":1:" + stack.billingSql("""
                    SELECT expected_snapshot_hash FROM billing_finalization_runs WHERE run_id='%s'
                    """.formatted(runId)), stack.enrollmentSql("""
                    SELECT closure_id || ':' || final_registration_count || ':' || final_snapshot_hash
                    FROM enrollment_terms WHERE term_id='%s' AND lifecycle_status='CLOSED'
                    """.formatted(term.id())));
            var original = snapshotRow(stack.enrollmentSql("""
                    SELECT to_jsonb(r)::text FROM (
                        SELECT registration_id, student_id, term_id, section_id, course_id, course_code, credits
                        FROM registrations WHERE term_id='%s' AND status='ACTIVE'
                    ) AS r
                    """.formatted(term.id())));
            var loaded = snapshotRow(stack.billingSql("""
                    SELECT to_jsonb(r)::text FROM (
                        SELECT registration_id, student_id, term_id, section_id, course_id, course_code, credits
                        FROM final_registration_snapshot WHERE closure_id='%s'
                    ) AS r
                    """.formatted(closure)));
            assertEquals(original, loaded);
            assertEquals(active, loaded.required("registration_id").asString());
            var issued = invoicePage(stack, term, owner).at("/items/0");
            var voided = invoicePage(stack, term, canceller).at("/items/0");
            String issuedId = issued.required("invoiceId").asString();
            String identity = invoiceIdentity(stack, issuedId);
            assertTrue(identity.startsWith(closure + ":"));
            assertEquals(voidId, voided.required("invoiceId").asString());
            assertPayable(issued, "ISSUED", 3, 1_350_000, 1);
            assertPayable(voided, "VOID", 0, 0, 0);
            var line = issued.at("/lines/0");
            assertEquals(loaded.required("registration_id"), line.required("registrationId"));
            assertEquals(loaded.required("section_id"), line.required("sectionId"));
            assertEquals(loaded.required("course_id"), line.required("courseId"));
            assertEquals(loaded.required("course_code"), line.required("courseCode"));
            assertEquals(loaded.required("credits"), line.required("credits"));
            assertEquals(450_000, line.required("unitPriceVnd").asLong());
            assertEquals(1_350_000, line.required("lineAmountVnd").asLong());
            await("database clock passes the VOID due date", () -> "t".equals(stack.billingSql("""
                    SELECT clock_timestamp() > due_at FROM invoices WHERE invoice_id='%s'
                    """.formatted(voidId))));
            expect(stack.request("POST", paymentPath(voidId), finance, "{}", key()), 409, "INVOICE_NOT_ISSUED");
            assertEquals(voided, invoicePage(stack, term, canceller).at("/items/0"));
            assertEquals("0", stack.billingSql("SELECT count(*) FROM outbox_events WHERE aggregate_id='" + voidId + "'"));
            assertEquals("4", stack.billingSql("""
                    SELECT count(*) FROM audit_records WHERE outcome='SUCCESS' AND (
                        (action='FINALIZATION_REQUEST' AND resource_id='%s' AND correlation_id='%s')
                        OR (action IN ('FINALIZATION_SNAPSHOT_VERIFIED','FINALIZATION_COMPLETED') AND resource_id='%s')
                        OR (action='FINALIZATION_INVOICE_VOIDED' AND resource_id='%s'))
                    """.formatted(runId, correlation, runId, voidId)));
            verifyPayment(stack, term, owner, finance, issued);
            assertEquals(identity, invoiceIdentity(stack, issuedId));
        }
    }

    @Test
    void pendingDraftAlertRaisesAndClearsFromLiveApplicationMetrics() throws Exception {
        try (var fixture = new BillingInboxFixture(directory)) {
            fixture.start();
            var worker = fixture.launch("http://127.0.0.1:1", Map.of("SPRING_JMX_ENABLED", "true",
                    "MANAGEMENT_ENDPOINTS_JMX_EXPOSURE_INCLUDE", "metrics"));
            var jmx = metrics(worker);
            UUID term = UUID.randomUUID();
            UUID student = UUID.randomUUID();
            deliver(fixture, event(OPEN, lifecycle(term, fixture.policy(term, 450000), false, 3, 450000)));
            ObjectNode removed = registration(term, student, 6);
            deliver(fixture, event(CREATE, removed));
            for (int index = 0; index < 3; index++) deliver(fixture, event(CREATE, registration(term, student, 6)));
            assertEquals(0, metric(jmx, "sdu.billing.draft.reconciliation.pending", "VALUE"));
            var replacement = registration(term, student, 6);
            deliver(fixture, event(CREATE, replacement));
            assertEquals(1, metric(jmx, "sdu.billing.draft.reconciliation.pending", "VALUE"));
            await("positive app-derived pending age", () ->
                    metric(jmx, "sdu.billing.draft.reconciliation.oldest.seconds", "VALUE") > 0);
            assertEquals(24, fixture.number("SELECT total_credits FROM invoices WHERE term_id=?", term));

            String alert = Files.readString(Path.of(System.getProperty("sdu.repository.root"),
                    "docs/runbooks/billing-draft-reconciliation-age.sql"));
            assertEquals("ALERT", alertState(fixture, alert));
            deliver(fixture, event(CANCEL, cancel(removed)));
            assertEquals(0, metric(jmx, "sdu.billing.draft.reconciliation.pending", "VALUE"));
            assertEquals(0, metric(jmx, "sdu.billing.draft.reconciliation.oldest.seconds", "VALUE"));
            assertEquals("OK", alertState(fixture, alert));
            assertEquals(1, fixture.number("SELECT count(*) FROM invoice_lines WHERE registration_id=?", id(replacement, "registrationId")));
            assertEquals(0, fixture.number("SELECT count(*) FROM invoice_lines WHERE registration_id=?", id(removed, "registrationId")));
        }
    }

    private static String alertState(BillingInboxFixture fixture, String sql) throws Exception {
        try (var db = fixture.apps.connection("billing"); var statement = db.createStatement()) {
            statement.execute("SET sdu.billing_pending_age_seconds = '0'");
            try (var rows = statement.executeQuery(sql)) {
                assertTrue(rows.next());
                return rows.getString("alert_state");
            }
        }
    }

    private static void deliver(BillingInboxFixture fixture, ObjectNode event) throws Exception {
        fixture.publish(event);
        fixture.awaitReceipt(event);
    }

    private static JsonNode invoicePage(FoundationCompose stack, OpenTerm term, String student) throws Exception {
        return expectJson(stack.request("GET", term.studentInvoices(), student, null, Map.of()), 200);
    }

    private static String seats(FoundationCompose stack, OpenTerm term) throws Exception {
        return stack.enrollmentSql("SELECT used_seats FROM seat_ledger WHERE section_id='" + term.section() + "'");
    }

    private static String credits(FoundationCompose stack, OpenTerm term, String student) throws Exception {
        return stack.enrollmentSql("SELECT credits FROM student_term_state WHERE term_id='" + term.id()
                + "' AND student_id='" + student + "'");
    }

    private static JsonNode snapshotRow(String row) {
        assertFalse(row.isBlank());
        return JSON.readTree(row);
    }

    private static void assertPayable(JsonNode invoice, String state, int credits, long amount, int lines) {
        assertEquals(state, invoice.required("status").asString());
        assertEquals(credits, invoice.required("totalCredits").asInt());
        assertEquals(amount, invoice.required("amountVnd").asLong());
        assertEquals(lines, invoice.required("lines").size());
    }

    private static String paymentPath(String invoice) {
        return "/api/v1/invoices/" + invoice + "/simulate-payment";
    }

    private static String invoiceIdentity(FoundationCompose stack, String invoice) throws Exception {
        return stack.billingSql("SELECT closure_id || ':' || fee_policy_id FROM invoices WHERE invoice_id='" + invoice + "'");
    }

    private static Map<String, String> key() {
        return Map.of("Idempotency-Key", UUID.randomUUID().toString());
    }

    private static void verifyPayment(FoundationCompose stack, OpenTerm term, String owner, String finance,
                                      JsonNode issued) throws Exception {
        String invoice = issued.required("invoiceId").asString();
        String correlation = UUID.randomUUID().toString();
        var headers = Map.of("Idempotency-Key", UUID.randomUUID().toString(), "X-Correlation-Id", correlation);
        var payment = stack.request("POST", paymentPath(invoice), finance, "{}", headers);
        var body = expectJson(payment, 201);
        assertEquals("PAID", body.required("status").asString());
        assertEquals("PENDING", body.required("externalSyncStatus").asString());
        assertEquals(1_350_000, body.required("amountVnd").asLong());
        var retry = stack.request("POST", paymentPath(invoice), finance, "{}", headers);
        assertEquals(201, retry.statusCode(), retry.body());
        assertEquals(payment.body(), retry.body());
        expect(stack.request("POST", paymentPath(invoice), finance, "{}", key()), 409, "PAYMENT_ALREADY_RECORDED");
        var paid = invoicePage(stack, term, owner).at("/items/0");
        assertPayable(paid, "PAID", 3, 1_350_000, 1);
        for (String field : List.of("invoiceId", "studentId", "termId", "lines", "dueAt", "issuedAt")) {
            assertEquals(issued.required(field), paid.required(field), field);
        }
        String paymentId = body.required("paymentId").asString();
        await("confirmed delivery for both Billing event types", () -> "2".equals(stack.billingSql("""
                SELECT count(*) FROM outbox_events WHERE aggregate_id='%s' AND status='PUBLISHED'
                  AND (event_type='InvoiceIssued.v1' OR (event_type='PaymentRecorded.v1' AND correlation_id='%s'
                   AND payload #>> '{data,paymentId}' = '%s'))
                """.formatted(invoice, correlation, paymentId))));
        assertEquals("1", stack.billingSql("SELECT count(*) FROM payments WHERE invoice_id='" + invoice + "'"));
        assertEquals("1", stack.billingSql("""
                SELECT count(*) FROM audit_records WHERE resource_id='%s' AND action='SIMULATE_PAYMENT'
                    AND outcome='SUCCESS' AND correlation_id='%s'
                """.formatted(invoice, correlation)));
    }
}
