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
            AnalyticsRuntimeFixture.stop(first.process());
            AnalyticsRuntimeFixture.stop(second.process());
            change.putArray("users").add(original);
            Files.writeString(manifest, change.toString());
            apps.seedStudents(manifest);
            apps.launch("analytics", config);
            assertEquals(authoritative, apps.scalar("analytics", cohortQuery, id));
            assertEquals(0L,apps.scalar("analytics","SELECT count(*) FROM term_cohort_students WHERE student_id=?",changedStudent));
        }
    }
}
