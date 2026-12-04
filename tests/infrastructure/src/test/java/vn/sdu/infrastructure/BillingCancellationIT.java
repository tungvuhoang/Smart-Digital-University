package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;
import static vn.sdu.infrastructure.BillingReadIT.*;

class BillingCancellationIT {
    @TempDir Path temp;

    @Test
    void cancellationThroughEnrollmentAndRabbitReconcilesDraftOnce() throws Exception {
        try (var fixture = new BillingInboxFixture(temp)) {
            fixture.start();
            var apps = fixture.apps;
            var student = apps.launch("student", Map.of());
            var enrollmentEnv = fixture.rabbit.environment("enrollment");
            enrollmentEnv.putAll(Map.of("SDU_ENROLLMENT_OUTBOX_ENABLED", "true", "SDU_ENROLLMENT_INBOX_ENABLED", "true",
                    "SDU_ENROLLMENT_CLOSE_SCHEDULER_ENABLED", "false", "SDU_ENROLLMENT_STUDENT_BASE_URL", student.origin().toString(),
                    "SDU_ENROLLMENT_CLIENT_SECRET_FILE", apps.serviceSecret("enrollment").toString()));
            var enrollment = apps.launch("enrollment", enrollmentEnv);
            var billing = fixture.launch(enrollment.origin().toString(), Map.of("SDU_BILLING_STUDENT_BASE_URL", student.origin().toString()));
            var catalogEnv = fixture.rabbit.environment("catalog");
            catalogEnv.putAll(Map.of("SDU_CATALOG_OUTBOX_ENABLED", "true", "SDU_CATALOG_INBOX_ENABLED", "true",
                    "SDU_CATALOG_PREPARATION_WORKER_ENABLED", "true", "SDU_CATALOG_ENROLLMENT_BASE_URL", enrollment.origin().toString(),
                    "SDU_CATALOG_BILLING_BASE_URL", billing.origin().toString(), "SDU_CATALOG_CLIENT_SECRET_FILE",
                    apps.serviceSecret("catalog").toString()));
            var catalog = apps.launch("catalog", catalogEnv);

            String academic = apps.foundation().academicAdminToken();
            String owner = apps.foundation().studentToken();
            UUID studentId = field(expect(get(student.origin(), "/api/v1/me", owner), 200), "studentId");
            Instant now = Instant.ofEpochSecond(number(apps, "SELECT floor(extract(epoch FROM clock_timestamp()))"));
            var termPath = "/api/v1/admin/terms";
            UUID term = field(expect(call(catalog.origin(), "POST", termPath, academic, """
                    {"code":"%s","name":"AT-08 term","registrationOpenAt":"%s",
                    "registrationCloseAt":"%s","paymentDueAt":"%s"}
                    """.formatted(UUID.randomUUID(), now.minusSeconds(30), now.plusSeconds(3600), now.plusSeconds(7200)), null), 201), "termId");
            UUID course = field(expect(call(catalog.origin(), "POST", "/api/v1/admin/courses", academic,
                    """
                    {"code":"%s","name":"AT-08 course","defaultCredits":3}
                    """.formatted(UUID.randomUUID()), null), 201), "courseId");
            String sections = "/api/v1/admin/sections";
            UUID section = field(expect(call(catalog.origin(), "POST", sections, academic, """
                    {"termId":"%s","courseId":"%s","sectionCode":"A","capacity":30,"credits":3,
                    "scheduleSlots":[{"dayOfWeek":1,"startTime":"08:00:00","endTime":"10:00:00"}]}
                    """.formatted(term, course), null), 201), "sectionId");
            expect(call(catalog.origin(), "POST", sections + "/" + section + "/publish", academic, "{}", null), 200);
            expect(call(catalog.origin(), "POST", termPath + "/" + term + "/prepare", academic, "{}", null), 202);
            await("actual Enrollment term READY", () -> "READY".equals(expect(get(catalog.origin(),
                    termPath + "/" + term + "/registration-status", academic), 200).path("registrationStatus").asString()));
            expect(call(catalog.origin(), "POST", termPath + "/" + term + "/open", academic, "{}", null), 200);
            UUID registration = field(expect(call(enrollment.origin(), "POST", "/api/v1/registrations", owner,
                    "{\"sectionId\":\"" + section + "\"}", UUID.randomUUID()), 201), "registrationId");

            await("Billing commits DRAFT from actual Create", () -> fixture.number("""
                    SELECT count(*) FROM invoice_lines WHERE registration_id=? AND credits=3 AND line_amount_vnd=1350000
                    """, registration) == 1);
            var before = readInvoice(billing, term, owner);
            assertEquals(3, before.required("totalCredits").asInt());
            assertEquals(1350000, before.required("amountVnd").asLong());
            assertEquals(registration, field(before.required("lines").required(0), "registrationId"));
            assertEquals(1, seats(apps, section));
            assertEquals(3, credits(apps, term, studentId));

            String cancel = "/api/v1/registrations/" + registration;
            expect(call(enrollment.origin(), "DELETE", cancel, owner, null, null), 204);
            expect(call(enrollment.origin(), "DELETE", cancel, owner, null, null), 204);
            assertEquals(0, seats(apps, section));
            assertEquals(0, credits(apps, term, studentId));
            assertEquals(1, number(apps, """
                    SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type='EnrollmentCancelled.v1'
                    """, registration));
            await("Billing commits actual Cancel", () -> fixture.number("""
                    SELECT count(*) FROM inbox_events WHERE aggregate_id=? AND event_type='EnrollmentCancelled.v1' AND outcome='APPLIED'
                    """, registration) == 1);
            var after = readInvoice(billing, term, owner);
            assertEquals(before.required("invoiceId"), after.required("invoiceId"));
            assertEquals(before.required("version").asLong() + 1, after.required("version").asLong());
            assertEquals("DRAFT", after.required("status").asString());
            assertEquals(0, after.required("totalCredits").asInt());
            assertEquals(0, after.required("amountVnd").asLong());
            assertEquals(0, after.required("lines").size());
        }
    }

    private static UUID field(JsonNode item, String name) {
        return UUID.fromString(item.required(name).asString());
    }

    private static JsonNode readInvoice(S1Applications.Application billing, UUID term, String owner) throws Exception {
        return expect(get(billing.origin(), ME + "?termId=" + term, owner), 200).required("items").required(0);
    }

    private static long seats(S1Applications apps, UUID section) throws Exception {
        return number(apps, "SELECT used_seats FROM seat_ledger WHERE section_id=?", section);
    }

    private static long credits(S1Applications apps, UUID term, UUID student) throws Exception {
        return number(apps, "SELECT credits FROM student_term_state WHERE term_id=? AND student_id=?", term, student);
    }

    private static long number(S1Applications apps, String sql, Object... params) throws Exception {
        try (var db = apps.connection("enrollment"); var statement = db.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) statement.setObject(i + 1, params[i]);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        }
    }
}
