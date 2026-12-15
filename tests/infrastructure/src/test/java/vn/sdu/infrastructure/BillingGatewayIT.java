package vn.sdu.infrastructure;

import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static vn.sdu.infrastructure.BillingInboxFixture.await;

class BillingGatewayIT {
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path directory;

    @Test
    void financeReadsLocalFeePolicyWithStrongBrowserEtag() throws Exception {
        try (var stack = new FoundationCompose(directory, null, true)) {
            stack.upS1();
            String finance = stack.financeAdminToken();
            String student = stack.studentToken();
            String path = "/api/v1/admin/terms/" + UUID.randomUUID() + "/fee-policy";
            expect(stack.request("GET", path, finance, null, Map.of()), 404, "RESOURCE_NOT_FOUND");
            expect(stack.request("GET", path, student, null, Map.of()), 403, "FORBIDDEN");
            assertEquals(201, stack.status("PUT", path, finance,
                    "{\"unitPriceVnd\":480000,\"currency\":\"VND\"}", null));
            var read = stack.request("GET", path, finance, null, Map.of());
            assertEquals(200, read.statusCode(), read.body());
            assertEquals("\"1\"", read.headers().firstValue("ETag").orElseThrow());
            assertEquals(480000, JSON.readTree(read.body()).required("unitPriceVnd").asLong());
            assertEquals("DRAFT", JSON.readTree(read.body()).required("status").asString());
        }
    }

    @Test
    void composeRoutesOnlyPublicBillingOperationsWithTheirAuthorizedRoles() throws Exception {
        try (var stack = new FoundationCompose(directory, null, true)) {
            stack.upS1();
            stack.assertPrivate("billing-service", 8080);
            String finance = stack.financeAdminToken();
            String student = stack.studentToken();
            String term = UUID.randomUUID().toString();
            String invoice = UUID.randomUUID().toString();
            String adminTerm = "/api/v1/admin/terms/" + term;
            String payment = "/api/v1/invoices/" + invoice + "/simulate-payment";
            String internal = "/internal/v1/invoices/" + invoice + "/ownership";

            var own = stack.request("GET", "/api/v1/invoices/me?termId=" + term, student, null, Map.of());
            assertEquals(200, own.statusCode(), own.body());
            assertEquals(0, JSON.readTree(own.body()).required("totalElements").asInt());
            expect(stack.request("GET", "/api/v1/invoices/me", finance, null, Map.of()), 403, "FORBIDDEN");
            expect(stack.request("GET", "/api/v1/admin/invoices?termId=" + term, student, null, Map.of()), 403, "FORBIDDEN");
            var list = stack.request("GET", "/api/v1/admin/invoices?termId=" + term, finance, null, Map.of());
            assertEquals(200, list.statusCode(), list.body());
            assertEquals(0, JSON.readTree(list.body()).required("totalElements").asInt());
            assertEquals(201, stack.status("PUT", adminTerm + "/fee-policy", finance,
                    "{\"unitPriceVnd\":480000,\"currency\":\"VND\"}", null));
            expect(stack.request("POST", adminTerm + "/finalize-invoices", student, "{}", Map.of()), 403, "FORBIDDEN");
            expect(stack.request("POST", adminTerm + "/finalize-invoices", finance, "{}", Map.of()), 404, "RESOURCE_NOT_FOUND");
            expect(stack.request("GET", adminTerm + "/finalization-status", student, null, Map.of()), 403, "FORBIDDEN");
            expect(stack.request("GET", adminTerm + "/finalization-status", finance, null, Map.of()), 404, "RESOURCE_NOT_FOUND");
            expect(stack.request("POST", payment, student, "{}", Map.of()), 403, "FORBIDDEN");
            expect(stack.request("POST", payment, finance, "{}", Map.of()), 400, "MISSING_IDEMPOTENCY_KEY");
            expect(stack.request("POST", payment, finance, " ".repeat(65_537), Map.of()), 413, "REQUEST_TOO_LARGE");
            assertEquals(413, stack.chunkedPostStatus(payment, finance, " ".repeat(65_537)));

            String trace = UUID.randomUUID().toString();
            var missing = stack.request("POST", payment, finance, "{}", Map.of("Idempotency-Key", trace,
                    "X-Correlation-Id", trace));
            expect(missing, 404, "RESOURCE_NOT_FOUND");
            assertEquals(trace, missing.headers().firstValue("X-Correlation-Id").orElseThrow());
            assertEquals(trace, JSON.readTree(missing.body()).required("traceId").asString());
            assertEquals("1", stack.billingSql("""
                    SELECT count(*) FROM audit_records WHERE action='SIMULATE_PAYMENT' AND outcome='REJECTED'
                        AND correlation_id='%s' AND resource_id='%s'
                    """.formatted(trace, invoice)));
            expect(stack.request("GET", internal, finance, null, Map.of()), 403, "FORBIDDEN");
            String service = stack.serviceToken("integration", "billing.ownership.read");
            expect(stack.request("GET", internal, service, null, Map.of()), 401, "INVALID_TOKEN");
            expect(stack.request("GET", "/api/v1/invoices/" + invoice + "/sync-status", student, null, Map.of()),
                    403, "FORBIDDEN");

            verifyRunningWorkers(stack, student, finance);
        }
    }

    private static void verifyRunningWorkers(FoundationCompose stack, String student, String finance) throws Exception {
        String academic = stack.academicAdminToken();
        String other = stack.studentToken("sdu-test-student-002");
        var term = openTerm(stack, academic, 40);
        String registration = register(stack, term, student);
        String list = term.studentInvoices();
        await("Billing inbox creates DRAFT", () -> expectJson(stack.request("GET", list, student, null, Map.of()),
                200).at("/items/0/status").asString().equals("DRAFT"));
        assertEquals(0, expectJson(stack.request("GET", list, other, null, Map.of("X-Student-Id",
                expectJson(stack.request("GET", "/api/v1/me", student, null, Map.of()), 200)
                        .required("studentId").asString())), 200).required("totalElements").asInt());

        awaitClosed(stack, term, academic);
        expectJson(stack.request("POST", term.path() + "/finalize-invoices", finance, "{}", Map.of()), 202);
        await("Compose Billing issuance worker completes finalization", () -> "SUCCESS".equals(expectJson(
                stack.request("GET", term.path() + "/finalization-status", finance, null, Map.of()), 200)
                .required("status").asString()));
        var issued = expectJson(stack.request("GET", list, student, null, Map.of()), 200).required("items").required(0);
        assertEquals("ISSUED", issued.required("status").asString());
        assertEquals(registration, issued.at("/lines/0/registrationId").asString());
        assertEquals(1_350_000, issued.required("amountVnd").asLong());
        String invoice = issued.required("invoiceId").asString();
        await("Compose Billing publisher confirms InvoiceIssued", () -> "PUBLISHED".equals(stack.billingSql("""
                SELECT status FROM outbox_events WHERE aggregate_id='%s' AND event_type='InvoiceIssued.v1'
                """.formatted(invoice))));
    }

    static OpenTerm openTerm(FoundationCompose stack, String academic, int windowSeconds) throws Exception {
        Instant now = Instant.parse(stack.billingSql("SELECT to_char(clock_timestamp() AT TIME ZONE 'UTC',"
                + " 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"')"));
        Instant closeAt = now.plusSeconds(windowSeconds);
        String term = expectJson(stack.request("POST", "/api/v1/admin/terms", academic, """
                {"code":"%s","name":"Billing Compose","registrationOpenAt":"%s", "registrationCloseAt":"%s",
                 "paymentDueAt":"%s"}
                """.formatted(UUID.randomUUID(), now.minusSeconds(10), closeAt, closeAt.plusSeconds(8)), Map.of()),
                201).required("termId").asString();
        String termPath = "/api/v1/admin/terms/" + term;
        String course = expectJson(stack.request("POST", "/api/v1/admin/courses", academic, """
                {"code":"%s","name":"Billing Compose course","defaultCredits":3}
                """.formatted(UUID.randomUUID()), Map.of()), 201).required("courseId").asString();
        String sections = "/api/v1/admin/sections";
        String section = expectJson(stack.request("POST", sections, academic, """
                {"termId":"%s","courseId":"%s","sectionCode":"A","capacity":30,"credits":3,
                 "scheduleSlots":[{"dayOfWeek":1,"startTime":"08:00:00","endTime":"10:00:00"}]}
                """.formatted(term, course), Map.of()), 201).required("sectionId").asString();
        expectJson(stack.request("POST", sections + "/" + section + "/publish", academic, "{}", Map.of()), 200);
        expectJson(stack.request("POST", termPath + "/prepare", academic, "{}", Map.of()), 202);
        String lifecycle = termPath + "/registration-status";
        await("Enrollment term READY", () -> "READY".equals(expectJson(stack.request("GET", lifecycle, academic,
                null, Map.of()), 200).required("registrationStatus").asString()));
        expectJson(stack.request("POST", termPath + "/open", academic, "{}", Map.of()), 200);
        return new OpenTerm(term, section, closeAt);
    }

    static String register(FoundationCompose stack, OpenTerm term, String student) throws Exception {
        return expectJson(stack.request("POST", "/api/v1/registrations", student,
                "{\"sectionId\":\"" + term.section() + "\"}", Map.of("Idempotency-Key", UUID.randomUUID().toString())),
                201).required("registrationId").asString();
    }

    static void awaitClosed(FoundationCompose stack, OpenTerm term, String academic) throws Exception {
        Duration untilClose = Duration.between(Instant.now(), term.closeAt());
        if (untilClose.isPositive()) Thread.sleep(untilClose.plusMillis(100));
        await("Enrollment closes its registration window", () -> "CLOSED".equals(expectJson(stack.request("GET",
                term.path() + "/registration-status", academic, null, Map.of()), 200)
                .required("registrationStatus").asString()));
    }

    record OpenTerm(String id, String section, Instant closeAt) {
        String path() { return "/api/v1/admin/terms/" + id; }
        String studentInvoices() { return "/api/v1/invoices/me?termId=" + id; }
    }

    static JsonNode expectJson(HttpResponse<String> result, int status) {
        assertEquals(status, result.statusCode(), result.body());
        return JSON.readTree(result.body());
    }

    static void expect(HttpResponse<String> result, int status, String code) {
        assertEquals(code, expectJson(result, status).required("code").asString());
    }
}
