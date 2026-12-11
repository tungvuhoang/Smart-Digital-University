package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.await;

// Run explicitly against the protected Moodle 4.5.16 fixture, as with MoodleRuntimeAcceptance.
class MoodleReconciliationRuntimeAcceptance {
    @TempDir Path directory;

    @Test
    void repairsActualMoodleWhenAnOldInFlightMutationExecutesAfterTheLatestReadBack() throws Exception {
        var moodle = new MoodleRuntimeAcceptance.Runtime();
        long course = moodle.fixtureCourse();
        var entered = new CountDownLatch(1);
        var forward = new CountDownLatch(1);
        try (var cleanup = moodle.cleanup(course); var esb = new IntegrationIngressFixture(directory);
             var proxy = new MoodleRuntimeAcceptance.MoodleProxy(moodle.origin(), entered, forward)) {
            moodle.restore(course);
            esb.start();
            var created = IntegrationIngressFixture.event("enrollment-created");
            var cancelled = IntegrationIngressFixture.event("enrollment-cancelled");
            UUID student = UUID.fromString(created.at("/data/studentId").asString());
            UUID section = UUID.fromString(created.at("/data/sectionId").asString());
            MoodleAdapterIT.mapping(esb, "STUDENT", student, moodle.fixtureUser());
            MoodleAdapterIT.mapping(esb, "SECTION", section, course);
            var settings = reconciliation(moodle.settings(), true);
            settings.put("MOODLE_BASE_URL", proxy.origin());
            settings.put("MOODLE_RESPONSE_TIMEOUT_MS", "20000");
            esb.launch(settings);
            esb.publish(IntegrationIngressFixture.CREATED, created);
            assertTrue(entered.await(14, TimeUnit.SECONDS));
            try {
                esb.publish(IntegrationIngressFixture.CANCELLED, cancelled);
                esb.awaitReceipt(cancelled, "APPLIED");
                assertEquals("PENDING", esb.scalar("SELECT sync_status FROM target_state"));
                assertFalse(moodle.enrolled(course));
                esb.execute("""
                        UPDATE target_state SET lease_until=clock_timestamp()-interval '1 second';
                        UPDATE integration_tasks SET lease_until=clock_timestamp()-interval '1 second'
                        WHERE desired_version=1
                        """);
                MoodleAdapterIT.awaitStatus(esb, cancelled, "SUCCESS");
                assertFalse(moodle.enrolled(course));
            } finally {
                forward.countDown();
            }
            assertTrue(proxy.mutationAccepted.await(8, TimeUnit.SECONDS));
            assertTrue(moodle.enrolled(course), "Already-sent old mutation executed after the new task succeeded");
            esb.update("UPDATE target_state SET next_reconcile_at=clock_timestamp()");
            await("late Moodle mutation repaired", () -> !moodle.enrolled(course)
                    && "SUCCESS".equals(esb.scalar("SELECT sync_status FROM target_state")));
            assertEquals(1, proxy.mutations.get());
            assertEquals("SUPERSEDED", esb.scalar("SELECT status FROM integration_tasks WHERE desired_version=1"));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_audit WHERE action='INTEGRATION_DRIFT_VERIFIED'"));
            assertEquals(1d, esb.metric("sdu.integration.reconciliation.drift"));
            assertEquals(0L, esb.scalar("""
                    SELECT count(*) FROM outbox_events WHERE payload->'data'->>'desiredVersion'='1'
                      AND payload->'data'->>'syncStatus' NOT IN ('PENDING','PROCESSING')
                    """));
        } finally {
            forward.countDown();
        }
    }

    @Test
    void periodicMoodleDriftAndExhaustedReadBackUseRealMembershipAndVisibility() throws Exception {
        var moodle = new MoodleRuntimeAcceptance.Runtime();
        long course = moodle.fixtureCourse();
        try (var cleanup = moodle.cleanup(course); var esb = new IntegrationIngressFixture(directory)) {
            moodle.restore(course);
            esb.start();
            var created = IntegrationIngressFixture.event("enrollment-created");
            var cancelled = IntegrationIngressFixture.event("enrollment-cancelled");
            var student = UUID.fromString(created.at("/data/studentId").asString());
            var section = UUID.fromString(created.at("/data/sectionId").asString());
            MoodleAdapterIT.mapping(esb, "STUDENT", student, moodle.fixtureUser());
            MoodleAdapterIT.mapping(esb, "SECTION", section, course);
            esb.launch(reconciliation(moodle.settings(), true));
            esb.publish(IntegrationIngressFixture.CREATED, created);
            MoodleAdapterIT.awaitStatus(esb, created, "SUCCESS");
            esb.publish(IntegrationIngressFixture.CANCELLED, cancelled);
            MoodleAdapterIT.awaitStatus(esb, cancelled, "SUCCESS");
            assertFalse(moodle.enrolled(course));
            var originalVersion = esb.scalar("SELECT status_version FROM target_state");
            moodle.enrollFixtureUser();
            var deadline = Instant.now().plusSeconds(42);
            while (Instant.now().isBefore(deadline) && moodle.enrolled(course)) Thread.sleep(350);
            assertFalse(moodle.enrolled(course), "30s periodic scan detects drift and restores current desired state");
            await("corrective cycle completes", () -> "SUCCESS".equals(esb.scalar("SELECT sync_status FROM target_state")));
            assertEquals(1, esb.scalar("SELECT retry_cycle FROM integration_tasks WHERE desired_version=2"));
            assertEquals(2L, esb.scalar("SELECT total_attempts FROM integration_tasks WHERE desired_version=2"));
            assertEquals("SUCCESS", esb.scalar("SELECT status FROM integration_tasks WHERE desired_version=1"));
            assertEquals(0, esb.scalar("SELECT retry_cycle FROM integration_tasks WHERE desired_version=1"));
            assertEquals(1L, esb.scalar("""
                    SELECT count(*) FROM outbox_events WHERE payload->'data'->>'desiredVersion'='1'
                      AND payload->'data'->>'syncStatus'='SUCCESS'
                    """));
            assertTrue((long) esb.scalar("SELECT status_version FROM target_state") > (long) originalVersion);
            assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_audit WHERE action='INTEGRATION_DRIFT_VERIFIED'"));

            esb.kill();
            String key = student + ":" + section;
            IntegrationReconciliationIT.exhaust(esb, key);
            esb.update("UPDATE target_state SET last_verified_at=NULL");
            esb.launch(reconciliation(moodle.restrictedSettings(), false));
            await("restricted read-back completed without verification", () -> Boolean.TRUE.equals(esb.scalar("""
                    SELECT next_reconcile_at>clock_timestamp() AND claim_token IS NULL FROM target_state
                    """)));
            assertNull(esb.scalar("SELECT last_verified_at FROM target_state"));
            assertEquals("FAILED", esb.scalar("SELECT sync_status FROM target_state"));

            esb.kill();
            moodle.enrollFixtureUser();
            esb.update("UPDATE target_state SET next_reconcile_at=clock_timestamp()");
            esb.launch(reconciliation(moodle.settings(), true));
            await("verified mismatch recorded without starting another mutation", () -> esb.scalar(
                    "SELECT last_verified_at FROM target_state WHERE claim_token IS NULL") != null);
            assertTrue(moodle.enrolled(course));
            assertEquals("FAILED", esb.scalar("SELECT sync_status FROM target_state"));
            assertEquals(6, esb.scalar("SELECT attempts FROM integration_tasks WHERE desired_version=2"));
            assertEquals(18L, esb.scalar("SELECT total_attempts FROM integration_tasks WHERE desired_version=2"));

            moodle.restore(course);
            esb.update("UPDATE target_state SET next_reconcile_at=clock_timestamp()");
            await("exact Moodle read-back recovers FAILED", () -> "SUCCESS".equals(esb.scalar(
                    "SELECT sync_status FROM target_state")));
            assertEquals("SUCCESS:6:18:2", esb.scalar("""
                    SELECT status||':'||attempts||':'||total_attempts||':'||retry_cycle
                    FROM integration_tasks WHERE desired_version=2
                    """));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_audit WHERE action='INTEGRATION_RECONCILED'"));
        }
    }

    private static Map<String, String> reconciliation(Map<String, String> settings, boolean worker) {
        settings.put("SDU_INTEGRATION_WORKER_ENABLED", Boolean.toString(worker));
        settings.put("SDU_INTEGRATION_RECONCILE_ENABLED", "true");
        return settings;
    }
}
