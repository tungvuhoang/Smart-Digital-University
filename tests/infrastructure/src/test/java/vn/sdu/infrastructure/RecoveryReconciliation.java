package vn.sdu.infrastructure;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.erdtman.jcs.JsonCanonicalizer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static vn.sdu.infrastructure.RecoveryFixture.waitFor;

final class RecoveryReconciliation {
    private static final JsonMapper JSON = JsonMapper.shared();
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root")).toAbsolutePath().normalize();
    private static final Path RUNBOOKS = ROOT.resolve("docs/runbooks");
    private static final String VERIFIED_DIRECTORY = "/tmp/sdu-recovery-certify";
    private final RecoveryRehearsal recovery;
    private final RecoveryFixture fixture;
    private final FoundationCompose target;
    private final String actor;

    RecoveryReconciliation(RecoveryRehearsal recovery) {
        this.recovery = recovery;
        fixture = recovery.fixture;
        target = recovery.target;
        actor = RecoveryFixture.principal(recovery.operatorToken).required("sub").asString();
    }

    Result reconcileAndResume() throws Exception {
        Instant reconciliationAt = Instant.now();
        assertTrue(recovery.ingressBlocked());
        assertTrue(recovery.awaitingCertification());
        target.command("stop", "analytics-service", "student-service", "enrollment-service");
        Instant boundary = Instant.parse(target.ownerSql("student", """
                SELECT to_char(clock_timestamp() AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                """));

        verifyEnrollment();
        verifyBilling();
        verifyPairState();
        verifyOriginalCohort();
        int missing = reconcileProducerOutboxes();
        Map<String, Long> archiveCounts = verifyArchives(boundary);
        verifyOtherReceipts();
        assertEquals(0, missing);
        recovery.stage("09-owner-reconciliation", Map.of("archiveBoundary", boundary.toString(), "archiveCounts", archiveCounts,
                "knownMissingEffects", missing, "ingressBlocked", recovery.ingressBlocked()));

        target.command("up", "--no-deps", "--detach", "--wait", "--wait-timeout", "150", "student-service",
                "catalog-service", "enrollment-service", "billing-service", "legacy-accounting-soap");
        assertEquals(Files.readString(fixture.evidence.resolve("payment-read-back.xml")), fixture.soapStatus(target));
        assertEquals(fixture.ledger(fixture.source), fixture.ledger(target));
        assertEquals("1", target.ownerSql("legacy_accounting", "SELECT count(*) FROM ledger_records"));
        fixture.verifyRestoredMoodle();
        target.start("camel-esb");
        target.start("analytics-service");
        recovery.verifyBindings();
        waitFor("a fresh post-restore Analytics quorum observation", Duration.ofSeconds(60), () -> "t".equals(
                target.ownerSql("analytics", """
                        SELECT EXISTS (SELECT FROM analytics_operational_sample s
                            WHERE s.valid AND s.ready_depth=0 AND s.unacked_depth=0 AND s.observed_at>='%s'::timestamptz
                            AND s.observed_at BETWEEN clock_timestamp()-interval '60 seconds' AND clock_timestamp()
                            AND NOT EXISTS (SELECT FROM analytics_recovery_gap g
                                WHERE g.repaired_by IS NULL AND g.detected_at>s.observed_at))
                        """.formatted(boundary))));
        String certification = fixture.checkpointId + "-baseline";
        target.ownerScript("analytics", RUNBOOKS.resolve("analytics-baseline-certify.sql"),
                Map.of("boundary", boundary.toString(), "actor", actor, "audit_reference", certification,
                        "authority_audit", "09-owner-reconciliation.json", "archive_audit", "verified-archives.json",
                        "replay_audit", "08-resumed-replay.json"), VERIFIED_DIRECTORY);
        var baseline = JSON.readTree(target.ownerSql("analytics", "SELECT to_jsonb(b) FROM analytics_baseline b"));
        assertEquals(certification, baseline.required("audit_reference").asString());
        long expectedReceipts = archiveCounts.values().stream().mapToLong(Long::longValue).sum();
        assertEquals(expectedReceipts, baseline.at("/reconciliation/receiptCount").asLong());
        assertEquals("0", target.ownerSql("analytics", "SELECT count(*) FROM analytics_recovery_gap WHERE repaired_by IS NULL"));
        assertTrue(recovery.ingressBlocked());
        Instant reconciledAt = Instant.now();
        recovery.stage("10-certified-before-ingress", Map.of("baseline", baseline, "moodleLatestVerified", true,
                "accountingOneOriginalEffect", true, "reconciledAt", reconciledAt.toString()));

        target.start("gateway");
        String token = target.academicAdminToken();
        var response = target.request("GET", "/api/v1/dashboard?termId=" + fixture.closedTerm, token, null, Map.of());
        assertEquals(200, response.statusCode(), response::body);
        var dashboard = JSON.readTree(response.body());
        assertEquals("FRESH", dashboard.required("freshnessStatus").asString());
        assertTrue(dashboard.hasNonNull("academic"));
        replayOriginalCommands();
        Instant safeResumeAt = Instant.now();
        recovery.stage("11-safe-resume", Map.of("dashboard", dashboard, "sameKeyPayments", 1,
                "sameKeyRegistration", true, "actor", actor, "recovery", timing(reconciliationAt, reconciledAt, safeResumeAt, missing)));
        return new Result(safeResumeAt, missing, dashboard);
    }

    private void verifyEnrollment() throws Exception {
        String counters = """
                SELECT jsonb_build_object('seatMismatches', (SELECT count(*) FROM seat_ledger l
                    WHERE l.used_seats<>(SELECT count(*) FROM registrations r WHERE r.section_id=l.section_id AND status='ACTIVE')
                    OR l.used_seats NOT BETWEEN 0 AND l.capacity),
                    'creditMismatches', (SELECT count(*) FROM student_term_state s
                    WHERE s.credits<>(SELECT coalesce(sum(r.credits),0) FROM registrations r
                      WHERE r.student_id=s.student_id AND r.term_id=s.term_id AND status='ACTIVE') OR s.credits NOT BETWEEN 0 AND 24),
                    'active', (SELECT count(*) FROM registrations WHERE status='ACTIVE'),
                    'cancelled', (SELECT count(*) FROM registrations WHERE status='CANCELLED'))
                """;
        var restored = JSON.readTree(target.enrollmentSql(counters));
        assertEquals(JSON.readTree(fixture.source.enrollmentSql(counters)), restored);
        assertEquals(0, restored.required("seatMismatches").asLong());
        assertEquals(0, restored.required("creditMismatches").asLong());
        assertTrue(restored.required("active").asLong() > 0 && restored.required("cancelled").asLong() > 0);
        String closureSql = """
                SELECT jsonb_build_object('closure', closure_id, 'count', final_registration_count, 'hash', final_snapshot_hash)
                FROM enrollment_terms WHERE term_id='%s' AND lifecycle_status='CLOSED'
                """.formatted(fixture.closedTerm);
        var closure = JSON.readTree(target.enrollmentSql(closureSql));
        assertEquals(JSON.readTree(fixture.source.enrollmentSql(closureSql)), closure);
        String rows = """
                SELECT coalesce(jsonb_agg(jsonb_build_object('registrationId',registration_id,'studentId',student_id,
                    'termId',term_id,'sectionId',section_id,'courseId',course_id,'courseCode',course_code,'credits',credits)
                    ORDER BY registration_id),'[]'::jsonb) FROM %s WHERE %s
                """;
        var enrolled = JSON.readTree(target.enrollmentSql(rows.formatted("registrations",
                "term_id='" + fixture.closedTerm + "' AND status='ACTIVE'")));
        var billed = JSON.readTree(target.billingSql(rows.formatted("final_registration_snapshot",
                "closure_id='" + closure.required("closure").asString() + "'")));
        assertEquals(enrolled, billed);
        assertEquals(closure.required("count").asInt(), enrolled.size());
        byte[] bytes = new JsonCanonicalizer(enrolled.toString()).getEncodedUTF8();
        assertEquals(closure.required("hash").asString(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        var accounting = JSON.readTree(target.billingSql("""
                SELECT jsonb_build_object('closure',closure_id,'count',loaded_registration_count,'hash',expected_snapshot_hash)
                FROM billing_finalization_runs WHERE term_id='%s' AND status='SUCCESS'
                """.formatted(fixture.closedTerm)));
        assertEquals(closure, accounting);
        recovery.stage("enrollment-invariants", Map.of("counters", restored, "closure", closure, "immutableRows", enrolled));
    }

    private void verifyBilling() throws Exception {
        String billing = """
                SELECT jsonb_build_object('policies',(SELECT jsonb_agg(to_jsonb(p) ORDER BY term_id) FROM term_fee_policies p),
                    'invoices',(SELECT jsonb_agg(to_jsonb(i) ORDER BY invoice_id) FROM invoices i),
                    'lines',(SELECT jsonb_agg(to_jsonb(l) ORDER BY invoice_line_id) FROM invoice_lines l),
                    'payments',(SELECT jsonb_agg(to_jsonb(p) ORDER BY payment_id) FROM payments p),
                    'idempotency',(SELECT jsonb_agg(to_jsonb(i) ORDER BY request_id) FROM idempotency_requests i),
                    'audit',(SELECT jsonb_agg(to_jsonb(a) ORDER BY audit_id) FROM audit_records a))
                """;
        var restored = JSON.readTree(target.billingSql(billing));
        assertEquals(JSON.readTree(fixture.source.billingSql(billing)), restored);
        assertEquals(1, restored.required("payments").size());
        assertEquals(fixture.payment.toString(), restored.at("/payments/0/payment_id").asString());
        assertEquals("t", target.billingSql("""
                SELECT i.status='PAID' AND p.status='FROZEN' AND i.amount_vnd=b.amount_vnd AND i.amount_vnd=(
                    SELECT sum(l.line_amount_vnd) FROM invoice_lines l WHERE l.invoice_id=i.invoice_id
                    AND l.unit_price_vnd=p.unit_price_vnd AND l.fee_policy_id=p.fee_policy_id)
                FROM invoices i JOIN term_fee_policies p USING (fee_policy_id) JOIN payments b USING (invoice_id)
                WHERE i.invoice_id='%s'
                """.formatted(fixture.invoice)));
        recovery.stage("billing-integrity", Map.of("payment", fixture.payment, "invoice", fixture.invoice,
                "originalAuditAndResponse", true, "verifiedLines", restored.required("lines").size()));
    }

    private void verifyPairState() throws Exception {
        String pairs = target.enrollmentSql("""
                SELECT student_id || ':' || section_id || '=' || pair_version || ':' || desired_status
                FROM enrollment_pair_state ORDER BY student_id,section_id
                """);
        String desired = target.ownerSql("integration", """
                SELECT resource_key || '=' || desired_version || ':' || desired_state
                FROM target_state WHERE target='MOODLE' AND sync_status='SUCCESS' ORDER BY resource_key
                """);
        assertFalse(pairs.isBlank());
        assertEquals(pairs, desired);
        assertEquals("0", target.ownerSql("integration", "SELECT count(*) FROM target_state WHERE claim_token IS NOT NULL"));
        recovery.stage("integration-latest-pairs", Map.of("desired", desired.lines().toList()));
    }

    private void verifyOriginalCohort() throws Exception {
        var captured = target.ownerSql("analytics", """
                SELECT s.student_id FROM term_cohorts c JOIN term_cohort_students s USING (cohort_id)
                WHERE c.term_id='%s' ORDER BY s.student_id
                """.formatted(fixture.closedTerm)).lines().toList();
        var current = target.ownerSql("student", "SELECT student_id FROM students WHERE status='ACTIVE' ORDER BY student_id")
                .lines().toList();
        assertTrue(captured.containsAll(current));
        assertEquals(2, captured.size() - current.size());
        Path original = fixture.evidence.resolve("analytics-cohort-original.csv");
        Path proof = recovery.audit.resolve("analytics-cohort-reconciled.csv");
        RecoveryCheckpoint.writeDurably(proof, RecoveryFixture.cohort(target));
        String expected = RecoveryCheckpoint.sha256(original);
        String actual = RecoveryCheckpoint.sha256(proof);
        assertEquals(expected, actual);
        target.ownerScript("analytics", RUNBOOKS.resolve("analytics-restore-authorize.sql"), Map.of("actor", actor,
                "checkpoint_audit", fixture.checkpointId + "-restore-authorize", "expected_cohort_sha256", expected,
                "actual_cohort_sha256", actual));
        recovery.stage("original-cohort", Map.of("capturedCount", captured.size(), "currentActiveCount", current.size(),
                "originalSha256", expected, "restoredSha256", actual));
    }

    private int reconcileProducerOutboxes() throws Exception {
        int missing = 0;
        for (String producer : RecoveryFixture.PRODUCERS) {
            String inventory = "SELECT event_id || ':' || payload_hash FROM outbox_events ORDER BY event_id";
            var expected = fixture.source.ownerSql(producer, inventory).lines().toList();
            var observed = target.ownerSql(producer, inventory).lines().toList();
            int uncovered = (int) expected.stream().filter(event -> !observed.contains(event)).count();
            missing += uncovered;
            assertEquals(expected, observed, producer + " identity and content inventory");
            assertEquals("0", target.ownerSql(producer, "SELECT count(*) FROM outbox_events WHERE status<>'PUBLISHED'"));
            recovery.stage(producer + "-outbox-reconciled", Map.of("expected", expected.size(), "observed", observed.size(),
                    "missing", uncovered));
        }
        return missing;
    }

    private Map<String, Long> verifyArchives(Instant boundary) throws Exception {
        Map<String, Long> counts = new LinkedHashMap<>();
        Map<String, String> digests = new LinkedHashMap<>();
        target.command("exec", "-T", "postgres", "mkdir", "-p", VERIFIED_DIRECTORY);
        for (String owner : RecoveryFixture.PRODUCERS) {
            Path inventory = recovery.audit.resolve(owner + "-through-reconciliation.jsonl");
            RecoveryCheckpoint.writeDurably(inventory, target.ownerScript(owner, RUNBOOKS.resolve("analytics-archive-export.sql"),
                    Map.of("boundary", boundary.toString())));
            Path verified = recovery.audit.resolve(owner + ".verified.csv");
            var args = List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-jar",
                    ROOT.resolve("services/analytics/target/analytics-service-0.1.0-SNAPSHOT.jar").toString(),
                    "verify-archive", owner, inventory.toString());
            RecoveryCheckpoint.writeDurably(verified, target.run(args));
            counts.put(owner, Files.readString(verified).lines().count());
            digests.put(owner, RecoveryCheckpoint.sha256(inventory));
            target.command("cp", verified.toString(), "postgres:" + VERIFIED_DIRECTORY + "/" + verified.getFileName());
        }
        RecoveryCheckpoint.writeDurably(recovery.audit.resolve("verified-archives.json"), JSON.writeValueAsString(Map.of(
                "boundary", boundary.toString(), "actor", actor, "counts", counts, "archiveDigests", digests)));
        return counts;
    }

    private void verifyOtherReceipts() throws Exception {
        for (String owner : List.of("catalog", "enrollment", "billing", "integration")) {
            String expected = Files.readString(fixture.evidence.resolve(owner + "-inbox.jsonl"));
            String actual = target.ownerSql(owner, "SELECT to_jsonb(i) FROM inbox_events i ORDER BY event_id");
            assertEquals(expected, actual, owner + " committed receipts");
        }
    }

    private void replayOriginalCommands() throws Exception {
        var registration = target.request("POST", "/api/v1/registrations", target.studentToken(), fixture.registrationBody,
                Map.of("Idempotency-Key", fixture.registrationKey));
        var payment = target.request("POST", fixture.paymentPath(), target.financeAdminToken(), "{}",
                Map.of("Idempotency-Key", fixture.paymentKey));
        assertSameResponse(fixture.originalRegistration, registration);
        assertSameResponse(fixture.originalPayment, payment);
        assertEquals("1", target.billingSql("SELECT count(*) FROM payments"));
        assertEquals("1", target.ownerSql("legacy_accounting", "SELECT count(*) FROM ledger_records"));
        assertEquals(fixture.ledger(fixture.source), fixture.ledger(target));
    }

    static void assertSameResponse(HttpResponse<String> expected, HttpResponse<String> actual) {
        assertEquals(expected.statusCode(), actual.statusCode(), actual::body);
        assertEquals(JSON.readTree(expected.body()), JSON.readTree(actual.body()));
        for (String header : List.of("Content-Type", "Location")) {
            assertEquals(expected.headers().firstValue(header), actual.headers().firstValue(header), header);
        }
    }

    private Map<String, Object> timing(Instant reconciliationAt, Instant reconciledAt, Instant safeResume, int missing) {
        Instant cut = recovery.checkpoint.cut();
        return Map.of("checkpointAt", cut.toString(), "faultAt", recovery.faultAt.toString(), "restoreAt", recovery.restoreAt.toString(),
                "reconciliationCompletedAt", reconciledAt.toString(), "safeResumeAt", safeResume.toString(),
                "observedRpoMillis", Duration.between(cut, recovery.faultAt).toMillis(),
                "observedRtoMillis", Duration.between(recovery.faultAt, safeResume).toMillis(), "knownMissingEffects", missing,
                "phaseMillis", Map.of("checkpointVerification", Duration.between(recovery.faultAt, recovery.restoreAt).toMillis(),
                        "restoreAndReplay", Duration.between(recovery.restoreAt, reconciliationAt).toMillis(),
                        "reconciliationAndCertification", Duration.between(reconciliationAt, reconciledAt).toMillis(),
                        "safeResume", Duration.between(reconciledAt, safeResume).toMillis()));
    }

    record Result(Instant safeResumeAt, int missingCommittedEffects, JsonNode dashboard) {}
}
