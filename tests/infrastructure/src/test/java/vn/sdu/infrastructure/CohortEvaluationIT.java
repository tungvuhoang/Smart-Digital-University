package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;
import static vn.sdu.infrastructure.BillingReadIT.expect;
import static vn.sdu.infrastructure.BillingReadIT.get;

class CohortEvaluationIT {
    @TempDir Path directory;

    @Test
    void verifiesRealEnrollmentThenCapturesRealActiveCohortOnlyOnceAcrossRestart() throws Exception {
        try (var fixture = new BillingInboxFixture(directory)) {
            fixture.start();
            var apps = fixture.apps;
            apps.migrateAnalytics();
            apps.authorizeFirstAnalyticsBoot();
            var term = UUID.randomUUID();
            var fee = UUID.randomUUID();
            BillingSnapshotIT.seedReadyTerm(apps, term, fee);
            var enrollment = apps.launch("enrollment", Map.of());
            var student = apps.launch("student", Map.of());
            String path = "/internal/v1/terms/" + term + "/registration-status";
            String read = apps.foundation().serviceToken("analytics", "enrollment.term.read");
            await("authoritative close", () -> "CLOSED".equals(expect(get(enrollment.origin(), path, read), 200)
                    .required("status").asString()));
            var closed = apps.scalar("enrollment", """
                    SELECT payload::text FROM outbox_events
                    WHERE aggregate_id=? AND event_type='TermRegistrationClosed.v1'
                    """, term.toString());
            var closedEvent = (tools.jackson.databind.node.ObjectNode) JSON.readTree((String) closed);
            String snapshotPath = "/internal/v1/terms/" + term + "/registrations?closureId="
                    + closedEvent.required("data").required("closureId").asString();
            assertEquals(403,get(enrollment.origin(),snapshotPath,read).statusCode());
            var scoped = apps.foundation().serviceToken("analytics","enrollment.snapshot.read");
            assertEquals(400,get(enrollment.origin(),snapshotPath + "&cursor=invalid",scoped).statusCode());
            fixture.publish(closedEvent);
            var config = new HashMap<>(fixture.rabbit.environment("analytics"));
            config.put("SDU_ANALYTICS_INBOX_ENABLED", "true");
            config.put("SDU_ANALYTICS_CLIENT_SECRET_FILE", apps.serviceSecret("analytics").toString());
            config.put("SDU_ANALYTICS_ENROLLMENT_BASE_URL", enrollment.origin().toString());
            config.put("SDU_ANALYTICS_STUDENT_BASE_URL", "http://127.0.0.1:1");
            var analytics = apps.launch("analytics", config);
            String id = term.toString();
            await("verified snapshot during Student outage", () -> "VERIFIED".equals(apps.scalar("analytics",
                    "SELECT (SELECT snapshot_status FROM term_projection WHERE term_id=?)", id)));
            await("Student failure rescheduled durably", () -> (boolean) apps.scalar("analytics","""
                    SELECT EXISTS(SELECT 1 FROM snapshot_work JOIN term_closures USING(closure_id)
                    WHERE term_id=? AND claim_token IS NULL AND next_attempt_at>clock_timestamp())
                    """,id));
            assertEquals(0L, apps.scalar("analytics", "SELECT count(*) FROM alerts WHERE term_id=?", id));
            assertEquals(0L, apps.scalar("analytics", "SELECT count(*) FROM term_cohorts WHERE term_id=?", id));
            String academic = apps.foundation().academicAdminToken();
            String dashboardPath = "/api/v1/dashboard?termId=" + id;
            var withoutCohort = expect(get(analytics.origin(), dashboardPath, academic), 200);
            assertEquals("INCOMPLETE", withoutCohort.required("freshnessStatus").asString());
            assertTrue(withoutCohort.required("snapshotComplete").asBoolean());
            assertFalse(withoutCohort.has("academic"));
            AnalyticsRuntimeFixture.stop(analytics.process());
            Path realm = Path.of(System.getProperty("sdu.repository.root"), "infra/keycloak/sdu-realm.json");
            var change = JSON.createObjectNode().put("realm","sdu");
            var original = JSON.readTree(Files.readString(realm)).required("users").valueStream()
                    .filter(user -> "ACTIVE".equals(user.at("/attributes/sdu.fixture.status/0").asString("")))
                    .findFirst().orElseThrow();
            var profile = (tools.jackson.databind.node.ObjectNode)original.deepCopy();
            String changedStudent = profile.at("/attributes/sdu.fixture.studentId/0").asString();
            profile.withObject("/attributes").putArray("sdu.fixture.status").add("INACTIVE");
            change.putArray("users").add(profile);
            Path manifest = directory.resolve("status-change.json");
            Files.writeString(manifest,change.toString());
            apps.seedStudents(manifest);
            config.put("SDU_ANALYTICS_STUDENT_BASE_URL", student.origin().toString());
            var first = apps.launch("analytics", config);
            var second = apps.launch("analytics", config);
            String cohortQuery = "SELECT (SELECT cohort_id FROM term_cohorts WHERE term_id=?)";
            await("complete cohort", () -> apps.scalar("analytics", cohortQuery, id) != null);
            Object authoritative = apps.scalar("analytics", cohortQuery, id);
            assertEquals(0L,apps.scalar("analytics","SELECT count(*) FROM term_cohort_students WHERE student_id=?",changedStudent));
            long count = ((Number) apps.scalar("analytics", "SELECT expected_count FROM term_cohorts WHERE term_id=?", id)).longValue();
            assertTrue(count > 0);
            assertEquals(count, apps.scalar("analytics", """
                    SELECT count(*) FROM alerts a JOIN term_cohorts c USING(term_id)
                    JOIN term_cohort_students s ON s.cohort_id=c.cohort_id AND s.student_id=a.student_id
                    WHERE term_id=? AND evidence->>'activeCredits'='0' AND evidence->>'threshold'='12'
                      AND (evidence->>'cohortAsOf')::timestamptz=c.cohort_as_of AND a.status='OPEN'
                    """, id));
            var withCohort = expect(get(first.origin(), dashboardPath, academic), 200);
            assertTrue(withCohort.required("snapshotComplete").asBoolean());
            assertEquals(0L, withCohort.at("/academic/activeRegistrations").longValue());
            assertEquals(count, withCohort.at("/academic/lowCreditAlerts").longValue());
            var page = expect(get(first.origin(), "/api/v1/alerts?termId=" + id + "&size=1", academic), 200);
            assertEquals(count, page.required("totalElements").asLong());
            var evidence = page.required("items").required(0).required("evidence");
            assertEquals(0, evidence.required("activeCredits").asInt());
            assertEquals(12, evidence.required("threshold").asInt());
            assertEquals(closedEvent.at("/data/closureId"), evidence.required("closureId"));
            AnalyticsRuntimeFixture.stop(first.process());
            AnalyticsRuntimeFixture.stop(second.process());
            change.putArray("users").add(original);
            Files.writeString(manifest, change.toString());
            apps.seedStudents(manifest);
            var operational = apps.launch("analytics", config);
            assertEquals(authoritative, apps.scalar("analytics", cohortQuery, id));
            assertEquals(0L,apps.scalar("analytics","SELECT count(*) FROM term_cohort_students WHERE student_id=?",changedStudent));

            var cohortToken = apps.foundation().serviceToken("analytics", "student.cohort.read");
            String cohortPath = "/internal/v1/students?status=ACTIVE";
            var current = expect(get(student.origin(), cohortPath, cohortToken), 200);
            var repeated = expect(get(student.origin(), cohortPath, cohortToken), 200);
            assertTrue(current.required("students").valueStream()
                    .anyMatch(entry -> changedStudent.equals(entry.required("studentId").asString())));
            assertEquals(current.required("students"), repeated.required("students"));
            assertNotEquals(current.required("cohortId"), repeated.required("cohortId"));
            assertNotEquals(authoritative.toString(), current.required("cohortId").asString());
            String checkpoint = """
                    SELECT jsonb_build_object('closure',t.closure_id,'capture',to_jsonb(c),
                        'memberships', (SELECT jsonb_agg(student_id ORDER BY student_id)
                            FROM term_cohort_students WHERE cohort_id=c.cohort_id),
                        'lowCredits', (SELECT jsonb_agg(to_jsonb(a) ORDER BY alert_id)
                            FROM alerts a WHERE a.term_id=t.term_id AND rule_code='LOW_CREDITS'))::text
                    FROM term_projection t JOIN term_cohorts c USING(term_id)
                    """;
            try (var originalDb = apps.connection("analytics"); var sql = originalDb.createStatement()) {
                Object committed = OverduePaymentIT.scalar(originalDb, checkpoint);
                String system = apps.foundation().systemAdminToken();
                String duplicates = "/actuator/metrics/sdu.inbox.duplicates";
                var beforeReplay = expect(get(operational.origin(), duplicates, system), 200)
                        .at("/measurements/0/value").asDouble(-1);
                assertTrue(beforeReplay >= 0);
                fixture.publish(closedEvent);
                await("duplicate closure replay processed", () ->
                        expect(get(operational.origin(), duplicates, system), 200)
                            .at("/measurements/0/value").asDouble(-1) == beforeReplay + 1);
                assertEquals(committed, OverduePaymentIT.scalar(originalDb, checkpoint));
                sql.executeUpdate("""
                        INSERT INTO analytics_operational_sample(observed_at,valid,ready_depth,unacked_depth)
                        VALUES (clock_timestamp(),true,0,0)
                        """);
            }
            try (var originalDb = apps.connection("analytics"); var restoredDb = apps.restoreAnalyticsCheckpoint();
                 var sql = restoredDb.createStatement()) {
                assertEquals(OverduePaymentIT.scalar(originalDb, checkpoint), OverduePaymentIT.scalar(restoredDb, checkpoint));
                assertEquals(1L, OverduePaymentIT.scalar(restoredDb, "SELECT count(*) FROM analytics_operational_sample"));
                apps.fenceRestoredAnalytics();
                assertEquals(0L, OverduePaymentIT.scalar(restoredDb, "SELECT count(*) FROM analytics_operational_sample"));
                assertEquals(1L, OverduePaymentIT.scalar(restoredDb,
                        "SELECT count(*) FROM analytics_recovery_gap WHERE reason_code='RESTORE_UNVERIFIED' AND repaired_by IS NULL"));
                try (var row = sql.executeQuery("""
                        SELECT analytics_capture_allowed(closed_at)
                        FROM term_closures
                        """)) {
                    assertTrue(row.next());
                    assertFalse(row.getBoolean(1));
                }
                sql.executeUpdate("DELETE FROM term_cohort_students");
                sql.executeUpdate("DELETE FROM term_cohorts");
                sql.executeUpdate("UPDATE term_projection SET cohort_as_of=NULL");
                assertEquals(0L, OverduePaymentIT.scalar(restoredDb, "SELECT count(*) FROM term_cohorts"));
                assertEquals(false, OverduePaymentIT.scalar(restoredDb,
                        "SELECT analytics_capture_allowed(closed_at) FROM term_closures"));
                var restoredConfig = new HashMap<>(config);
                restoredConfig.put("SDU_ANALYTICS_JDBC_URL", restoredDb.getMetaData().getURL());
                restoredConfig.put("SDU_ANALYTICS_INBOX_ENABLED", "false");
                var restored = apps.launch("analytics", restoredConfig);
                var missing = expect(get(restored.origin(), dashboardPath, academic), 200);
                assertEquals("INCOMPLETE", missing.required("freshnessStatus").asString());
                assertTrue(missing.required("snapshotComplete").asBoolean());
                assertFalse(missing.has("academic"));
                assertEquals(0L, OverduePaymentIT.scalar(restoredDb, "SELECT count(*) FROM term_cohorts"));
            }
        }
    }
}
