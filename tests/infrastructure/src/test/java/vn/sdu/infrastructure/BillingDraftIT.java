package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;

class BillingDraftIT {
    @TempDir static Path temp;
    private static BillingInboxFixture fixture;
    private static S1Applications.Application billing;

    @BeforeAll
    static void start() throws Exception {
        fixture = new BillingInboxFixture(temp);
        fixture.start();
        billing = fixture.launch("http://127.0.0.1:1");
    }

    @AfterAll
    static void stop() throws Exception {
        if (fixture != null) fixture.close();
    }

    @Test
    void outOfOrderDeliveryPreservesWholeDraftAndReconcilesAfterRestart() throws Exception {
        UUID term = open(375299968947541L);
        UUID student = UUID.randomUUID();
        var accepted = new ArrayList<ObjectNode>();
        for (int i = 0; i < 4; i++) {
            var data = registration(term, student, 6).put("courseCode", "COURSE-" + i);
            accepted.add(data);
            consume(event(CREATE, data));
        }
        var lastValid = invoice(term, student);
        assertAmount(lastValid, 24, 9_007_199_254_740_984L);
        assertEquals(4, lastValid.required("lines").size());
        var replacement = registration(term, student, 6).put("courseCode", "REPLACEMENT");
        var create = event(CREATE, replacement);
        consume(create);
        await("ACK of valid delivery at 30 projected credits", () -> fixture.rabbit.depth(QUEUE) == 0);
        assertEquals(30, credits(term, student));
        assertEquals(lastValid, invoice(term, student));
        assertEquals(0, fixture.number("SELECT count(*) FROM dead_messages WHERE event_id=?", id(create, "eventId")));
        var pendingSince = pending(term, student);
        assertNotNull(pendingSince);

        billing.process().destroyForcibly();
        assertTrue(billing.process().waitFor(10, TimeUnit.SECONDS));
        billing = fixture.launch("http://127.0.0.1:1");
        assertEquals(pendingSince, pending(term, student));
        assertEquals(lastValid, invoice(term, student));
        fixture.publish(create.deepCopy());
        consume(event(CREATE, replacement));
        consume(event(CANCEL, cancel(registration(term, student, 2))));
        assertEquals(30, credits(term, student));
        assertEquals(pendingSince, pending(term, student));

        var dropped = accepted.removeFirst();
        accepted.add(replacement);
        var cancel = event(CANCEL, cancel(dropped));
        consume(cancel);
        assertEquals(24, credits(term, student));
        assertNull(pending(term, student));
        var rebuilt = invoice(term, student);
        assertAmount(rebuilt, 24, 9_007_199_254_740_984L);
        assertEquals(lastValid.required("id"), rebuilt.required("id"));
        assertEquals(lastValid.required("version").asLong() + 1, rebuilt.required("version").asLong());
        assertEquals(accepted.stream().map(item -> item.required("registrationId").asString()).sorted().toList(),
                rebuilt.required("lines").valueStream().map(line -> line.required("id").asString()).sorted().toList());
        assertTrue(rebuilt.required("lines").valueStream().allMatch(line -> line.required("price").asLong() == 375299968947541L
                && line.required("amount").asLong() == 2_251_799_813_685_246L && line.required("credits").asInt() == 6));
        consume(event(CREATE, dropped));
        consume(event(CANCEL, cancel(dropped)));
        fixture.publish(cancel.deepCopy());
        assertEquals(rebuilt, invoice(term, student));
        assertEquals(0, fixture.number("SELECT count(*) FROM invoices WHERE total_credits > 24"));
    }

    @Test
    void exactFrozenLinesAndLastCancelKeepAnEmptyDraft() throws Exception {
        UUID term = open(450000);
        UUID student = UUID.randomUUID();
        var first = registration(term, student, 3);
        var second = registration(term, student, 2);
        consume(event(CREATE, first));
        consume(event(CREATE, second));
        var draft = invoice(term, student);
        assertAmount(draft, 5, 2250000);
        assertEquals(List.of(900000L, 1350000L), draft.required("lines").valueStream()
                .map(line -> line.required("amount").asLong()).sorted().toList());
        assertEquals("FROZEN", fixture.scalar("SELECT status FROM term_fee_policies WHERE term_id=?", term));
        assertEquals(450000, fixture.number("SELECT unit_price_vnd FROM term_fee_policies WHERE term_id=?", term));

        consume(event(CANCEL, cancel(first)));
        assertAmount(invoice(term, student), 2, 900000);
        consume(event(CANCEL, cancel(second)));
        var empty = invoice(term, student);
        assertAmount(empty, 0, 0);
        assertEquals(0, empty.required("lines").size());
        assertEquals(draft.required("id"), empty.required("id"));

        UUID neverActive = UUID.randomUUID();
        var lateCreate = registration(term, neverActive, 4);
        consume(event(CANCEL, cancel(lateCreate)));
        consume(event(CREATE, lateCreate));
        assertNull(invoice(term, neverActive));
    }

    @Test
    void draftWriteFailureRollsBackReceiptAndProjection() throws Exception {
        UUID term = open(450000);
        UUID student = UUID.randomUUID();
        var create = event(CREATE, registration(term, student, 3).put("courseCode", "FAIL_DRAFT"));
        fixture.execute("ALTER TABLE invoice_lines ADD CONSTRAINT billing_test_fail_draft CHECK (course_code <> 'FAIL_DRAFT')");
        try {
            fixture.publish(create);
            await("in-flight delivery while line write fails",
                    () -> fixture.rabbit.ready(QUEUE) == 0 && fixture.rabbit.depth(QUEUE) > 0);
            assertEquals(0, fixture.number("SELECT count(*) FROM inbox_events WHERE event_id=?", id(create, "eventId")));
            assertEquals(0, credits(term, student));
            assertNull(invoice(term, student));
        } finally {
            fixture.execute("ALTER TABLE invoice_lines DROP CONSTRAINT billing_test_fail_draft");
        }
        fixture.awaitReceipt(create);
        assertAmount(invoice(term, student), 3, 1350000);
    }

    private static void consume(ObjectNode event) throws Exception {
        fixture.publish(event);
        fixture.awaitReceipt(event);
    }

    private static UUID open(long price) throws Exception {
        UUID term = UUID.randomUUID();
        consume(event(OPEN, lifecycle(term, fixture.policy(term, price), false, 3, price)));
        return term;
    }

    private static long credits(UUID term, UUID student) throws Exception {
        return fixture.number("""
                SELECT COALESCE(sum(credits),0) FROM enrollment_projection WHERE term_id=? AND student_id=? AND status='ACTIVE'
                """, term, student);
    }

    private static Object pending(UUID term, UUID student) throws Exception {
        return fixture.scalar("SELECT pending_since FROM draft_reconciliation_pending WHERE term_id=? AND student_id=?", term, student);
    }

    private static JsonNode invoice(UUID term, UUID student) throws Exception {
        var json = fixture.scalar("""
                SELECT jsonb_build_object('id',i.invoice_id,'status',i.status,'credits',i.total_credits,'amount',i.amount_vnd,
                  'due',i.due_at,'version',i.version,'policy',i.fee_policy_id,'updated',i.updated_at,
                  'lines',COALESCE((SELECT jsonb_agg(jsonb_build_object('line',l.invoice_line_id,'id',l.registration_id,
                    'course',l.course_id,'code',l.course_code,'section',l.section_id,'credits',l.credits,'price',l.unit_price_vnd,
                    'amount',l.line_amount_vnd,'policy',l.fee_policy_id) ORDER BY l.registration_id)
                    FROM invoice_lines l WHERE l.invoice_id=i.invoice_id),'[]'::jsonb))::text
                FROM invoices i WHERE i.term_id=? AND i.student_id=?
                """, term, student);
        return json == null ? null : JSON.readTree(json.toString());
    }

    private static void assertAmount(JsonNode invoice, int credits, long amount) {
        assertNotNull(invoice);
        assertEquals("DRAFT", invoice.required("status").asString());
        assertEquals(credits, invoice.required("credits").asInt());
        assertEquals(amount, invoice.required("amount").asLong());
    }
}
