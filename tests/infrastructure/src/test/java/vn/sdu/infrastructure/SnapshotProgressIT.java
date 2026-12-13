package vn.sdu.infrastructure;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.HashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.erdtman.jcs.JsonCanonicalizer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;

class SnapshotProgressIT {
    @TempDir Path directory;

    @Test
    void commitsPagesUnderTheCurrentClaimAndPublishesOnlyVerifiedRows() throws Exception {
        try (var fixture = new BillingInboxFixture(directory)) {
            fixture.start();
            var apps = fixture.apps;
            apps.migrateAnalytics();
            apps.authorizeFirstAnalyticsBoot();
            var term = UUID.randomUUID();
            var data = lifecycle(term, UUID.randomUUID(), true, 4, 450000);
            var closure = id(data, "closureId");
            UUID eleven = UUID.randomUUID(), twelve = UUID.randomUUID(), zero = UUID.randomUUID();
            var rows = JSON.createArrayNode();
            for (int i = 0; i < 4; i++) {
                var row = registration(term, i < 2 ? eleven : twelve, i == 0 ? 5 : 6);
                row.remove(List.of("status", "registeredAt", "cancelledAt", "enrollmentPairVersion"));
                rows.add(row.put("registrationId", new UUID(0, i+1).toString()));
            }
            data.put("registrationCount",4).put("snapshotHash", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(new JsonCanonicalizer(rows.toString()).getEncodedUTF8())));
            var page = JSON.createObjectNode().put("termId",term.toString()).put("closureId",closure.toString())
                    .put("totalRegistrations",4);
            var first = page.deepCopy().put("nextCursor","page2");
            first.putArray("items").add(rows.get(0)).add(rows.get(0)).add(rows.get(1));
            var last = page.deepCopy().putNull("nextCursor");
            last.putArray("items").add(rows.get(1)).add(rows.get(2)).add(rows.get(3));
            var cohort = JSON.createObjectNode().put("cohortId",UUID.randomUUID().toString())
                    .put("asOf","2026-12-06T01:02:03Z").put("totalStudents",3);
            var members = cohort.putArray("students");
            for (var student : List.of(zero, eleven, twelve)) members.addObject().put("studentId",student.toString());
            var emptyTerm = UUID.randomUUID();
            var emptyClosure = lifecycle(emptyTerm, UUID.randomUUID(), true, 4, 450000);
            var emptyPage = JSON.createObjectNode().put("termId",emptyTerm.toString())
                    .put("closureId",id(emptyClosure,"closureId").toString()).put("totalRegistrations",0).putNull("nextCursor");
            emptyPage.putArray("items");
            var emptyCohort = cohort.deepCopy().put("cohortId",UUID.randomUUID().toString()).put("totalStudents",0);
            emptyCohort.putArray("students");
            var mode = new AtomicReference<>("wrong identity");
            var observed = new ConcurrentHashMap<String,AtomicInteger>();
            var peer = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            peer.createContext("/internal/v1/", exchange -> {
                String state = mode.get();
                int status = 200;
                ObjectNode body = first;
                boolean next = exchange.getRequestURI().getQuery().contains("cursor=");
                if (state.equals("empty")) {
                    body = exchange.getRequestURI().getPath().endsWith("students") ? emptyCohort : emptyPage;
                } else if (exchange.getRequestURI().getPath().endsWith("students")) {
                    body = cohort.deepCopy();
                    if (state.equals("partial cohort")) body.put("totalStudents",4);
                    if (state.equals("duplicate cohort"))
                        ((ObjectNode)body.required("students").get(0)).put("studentId",eleven.toString());
                } else if (state.equals("fence progress")) {
                    replaceClaim(apps, closure);
                } else if (state.equals("wrong identity")) {
                    body = first.deepCopy().put("closureId", UUID.randomUUID().toString());
                } else if (state.equals("wrong count")) {
                    body = first.deepCopy().put("totalRegistrations", 5);
                } else if (next) {
                    body = last.deepCopy();
                    if (state.equals("outage")) status = 503;
                    if (state.equals("timeout")) {
                        try { Thread.sleep(2500); } catch (InterruptedException stop) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(stop);
                        }
                    }
                    if (state.equals("invalid cursor")) {
                        status = 400;
                        body = JSON.createObjectNode().put("code","INVALID_CURSOR");
                    }
                    if (state.equals("conflict")) ((ObjectNode) body.required("items").get(0)).put("credits",2);
                    if (state.equals("bad hash")) ((ObjectNode) body.required("items").get(1)).put("courseCode","CHANGED");
                    if (state.equals("fence completion")) {
                        replaceClaim(apps, closure);
                    }
                }
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                try {
                    exchange.sendResponseHeaders(status,bytes.length);
                    try (var stream = exchange.getResponseBody()) { stream.write(bytes); }
                } finally {
                    observed.computeIfAbsent(state,key->new AtomicInteger()).incrementAndGet();
                    exchange.close();
                }
            });
            peer.start();
            try {
                var config = new HashMap<>(fixture.rabbit.environment("analytics"));
                config.put("SDU_ANALYTICS_INBOX_ENABLED","true");
                config.put("SDU_ANALYTICS_CLIENT_SECRET_FILE",apps.serviceSecret("analytics").toString());
                String origin = "http://127.0.0.1:"+peer.getAddress().getPort();
                config.put("SDU_ANALYTICS_ENROLLMENT_BASE_URL",origin);
                config.put("SDU_ANALYTICS_STUDENT_BASE_URL",origin);
                var process = apps.launch("analytics",config);
                fixture.publish(event(CLOSED,data));
                for (String fault : List.of("wrong identity","wrong count","fence progress","cursor write failure",
                        "outage","timeout","invalid cursor","conflict","bad hash","fence completion")) {
                    mode.set(fault);
                    await(fault, () -> observed.getOrDefault(fault,new AtomicInteger()).get() >= (fault.startsWith("fence") ? 1 : 2));
                    assertEquals(0L, apps.scalar("analytics","SELECT count(*) FROM final_term_registrations WHERE closure_id=?",closure.toString()));
                    assertEquals(0L, apps.scalar("analytics","SELECT count(*) FROM alerts WHERE term_id=?",term.toString()));
                    if (fault.equals("fence progress")) {
                        assertEquals(0L, apps.scalar("analytics","SELECT count(*) FROM snapshot_staging WHERE closure_id=?",closure.toString()));
                        assertNull(apps.scalar("analytics","SELECT cursor FROM snapshot_work WHERE closure_id=?",closure.toString()));
                        try (var db = apps.connection("analytics"); var sql = db.createStatement()) {
                            sql.execute("ALTER TABLE snapshot_work ADD CONSTRAINT fixture_cursor_failure CHECK (cursor IS NULL)");
                        }
                        mode.set("cursor write failure");
                        expireClaim(apps,closure);
                    }
                    if (fault.equals("cursor write failure")) {
                        assertEquals(0L,apps.scalar("analytics","SELECT count(*) FROM snapshot_staging WHERE closure_id=?",closure.toString()));
                        assertNull(apps.scalar("analytics","SELECT cursor FROM snapshot_work WHERE closure_id=?",closure.toString()));
                        try (var db = apps.connection("analytics"); var sql = db.createStatement()) {
                            sql.execute("ALTER TABLE snapshot_work DROP CONSTRAINT fixture_cursor_failure");
                        }
                    }
                    if (fault.equals("outage") || fault.equals("fence completion")) {
                        assertEquals("page2",apps.scalar("analytics","SELECT cursor FROM snapshot_work WHERE closure_id=?",closure.toString()));
                        assertEquals(2L, apps.scalar("analytics","SELECT count(*) FROM snapshot_staging WHERE closure_id=?",closure.toString()));
                    }
                }
                AnalyticsRuntimeFixture.stop(process.process());
                expireClaim(apps,closure);
                mode.set("partial cohort");
                apps.launch("analytics",config);
                for (String fault : List.of("partial cohort","duplicate cohort")) {
                    mode.set(fault);
                    await(fault, () -> observed.getOrDefault(fault,new AtomicInteger()).get()>=2);
                    assertEquals("VERIFIED",apps.scalar("analytics","SELECT snapshot_status FROM term_projection WHERE term_id=?",term.toString()));
                    assertEquals(0L,apps.scalar("analytics","SELECT count(*) FROM term_cohorts WHERE term_id=?",term.toString()));
                    assertEquals(0L,apps.scalar("analytics","SELECT count(*) FROM alerts WHERE term_id=?",term.toString()));
                }
                apps.launch("analytics",config);
                mode.set("success");
                await("cohort", () -> apps.scalar("analytics","SELECT (SELECT cohort_id FROM term_cohorts WHERE term_id=?)",term.toString())!=null);
                assertEquals(4L,apps.scalar("analytics","SELECT count(*) FROM final_term_registrations WHERE closure_id=?",closure.toString()));
                assertEquals(2L,apps.scalar("analytics","SELECT count(*) FROM alerts WHERE term_id=?",term.toString()));
                assertEquals("11",apps.scalar("analytics","SELECT evidence->>'activeCredits' FROM alerts WHERE student_id=?",eleven.toString()));
                assertEquals("0",apps.scalar("analytics","SELECT evidence->>'activeCredits' FROM alerts WHERE student_id=?",zero.toString()));
                mode.set("empty");
                fixture.publish(event(CLOSED,emptyClosure));
                await("empty cohort committed", () -> apps.scalar("analytics",
                        "SELECT (SELECT cohort_id FROM term_cohorts WHERE term_id=?)",emptyTerm.toString())!=null);
                assertEquals(0L,apps.scalar("analytics","SELECT count(*) FROM alerts WHERE term_id=?",emptyTerm.toString()));
                assertEquals(3,apps.scalar("analytics","SELECT expected_count FROM term_cohorts WHERE term_id=?",term.toString()));
                assertEquals(id(cohort,"cohortId"),apps.scalar("analytics","SELECT cohort_id FROM term_cohorts WHERE term_id=?",term.toString()));
                assertNull(apps.scalar("analytics","SELECT (SELECT alert_id FROM alerts WHERE student_id=?)",twelve.toString()));
                var late = registration(term,zero,3);
                fixture.publish(event(CREATE,late));
                await("late registration", () -> apps.scalar("analytics","SELECT (SELECT status FROM registration_projection WHERE registration_id=?)",
                        late.required("registrationId").asString()) != null);
                assertEquals(4L,apps.scalar("analytics","SELECT count(*) FROM final_term_registrations WHERE closure_id=?",closure.toString()));
                assertEquals("0",apps.scalar("analytics","SELECT evidence->>'activeCredits' FROM alerts WHERE student_id=?",zero.toString()));
            } finally { peer.stop(0); }
        }
    }

    private static void replaceClaim(S1Applications apps, UUID closure) {
        try (var db = apps.connection("analytics"); var fence = db.prepareStatement(
                "UPDATE snapshot_work SET claim_token=?,lease_until=clock_timestamp()+interval '1 hour' WHERE closure_id=?")) {
            fence.setObject(1,UUID.randomUUID());
            fence.setObject(2,closure);
            assertEquals(1,fence.executeUpdate());
        } catch (Exception failure) { throw new AssertionError(failure); }
    }

    private static void expireClaim(S1Applications apps, UUID closure) throws Exception {
        try (var db = apps.connection("analytics"); var stmt = db.prepareStatement(
                "UPDATE snapshot_work SET lease_until=clock_timestamp() WHERE closure_id=?")) {
            stmt.setObject(1,closure);
            assertEquals(1,stmt.executeUpdate());
        }
    }
}
