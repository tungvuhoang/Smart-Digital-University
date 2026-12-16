package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecoveryCheckpointIT {
    @TempDir
    Path runtime;

    @Test
    void capturesAnOwnerVerifiedCheckpointWithDurableAndPendingEvents() throws Exception {
        Path evidence = RecoveryCheckpoint.evidenceDirectory(runtime);
        try (var fixture = new RecoveryFixture(runtime.resolve("source"), evidence)) {
            var checkpoint = fixture.checkpoint();
            assertEquals(Set.of("student_db", "catalog_db", "enrollment_db", "billing_db", "integration_db",
                    "analytics_db", "legacy_accounting_db", "keycloak_db"), checkpoint.databases());
            assertTrue(checkpoint.archiveBoundary().isBefore(checkpoint.cut()));
            assertFalse(checkpoint.pendingEvent().equals(checkpoint.durableEvent()));
            assertTrue(checkpoint.quiescent());
            assertTrue(checkpoint.files().containsAll(Set.of("broker-volume.tar", "broker-definitions.json",
                    "analytics-cohort.csv", "billing-before-payment.dump", "payment-posted.json")));
            assertTrue(Files.size(evidence.resolve("analytics-cohort.csv")) > 0);
            RecoveryCheckpoint.verify(evidence, checkpoint.manifestHash());
            assertTrue(checkpoint.cut().isBefore(Instant.now()));
            try (var recovery = new RecoveryRehearsal(fixture, runtime.resolve("recovery"), checkpoint)) {
                recovery.restoreAndReplay();
                assertTrue(recovery.ingressBlocked());
                assertEquals(1, recovery.durableReceiptCount());
                assertTrue(recovery.awaitingCertification());
                var result = new RecoveryReconciliation(recovery).reconcileAndResume();
                assertEquals(0, result.missingCommittedEffects());
                assertEquals("FRESH", result.dashboard().required("freshnessStatus").asString());
                assertTrue(result.dashboard().required("snapshotComplete").asBoolean());
                assertTrue(result.dashboard().at("/academic/lowCreditAlerts").asLong() > 0);
                assertTrue(result.safeResumeAt().isAfter(recovery.faultAt));
            }
            try (var incident = new PaymentIncidentRehearsal(fixture, runtime.resolve("incident"), checkpoint)) {
                var resolution = incident.detectAndResolve();
                assertEquals(fixture.payment, resolution.paymentId());
                assertEquals(1, resolution.ledgerRows());
                assertFalse(resolution.acceptedReference().isBlank());
                assertTrue(Files.isRegularFile(resolution.incidentAudit()));
            }
        }
    }
}
