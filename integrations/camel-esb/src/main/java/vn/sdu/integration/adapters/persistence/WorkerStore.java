package vn.sdu.integration.adapters.persistence;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.integration.adapters.moodle.MoodleClient;
import vn.sdu.integration.adapters.persistence.MoodleMappingStore.Pair;
import vn.sdu.integration.application.IntegrationRetry;

@Repository
public class WorkerStore {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(WorkerStore.class);
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final IntegrationStatusOutbox outbox;
    private final MoodleMappingStore mappings;
    private final String moodleInstance;
    private final boolean accountingConfigured;
    private final MeterRegistry meters;

    public WorkerStore(JdbcTemplate jdbc, JdbcTransactionManager manager, IntegrationStatusOutbox outbox,
                       MoodleMappingStore mappings, ObjectProvider<MoodleClient> moodle, MeterRegistry meters,
                       @Value("${SDU_ACCOUNTING_SOAP_URL:}") String accountingEndpoint) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.mappings = mappings;
        this.meters = meters;
        var client = moodle.getIfAvailable();
        moodleInstance = client == null ? null : client.instance();
        accountingConfigured = !accountingEndpoint.isBlank();
        transactions = new TransactionTemplate(manager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transactions.setTimeout(3);
    }

    public List<Candidate> due(String target) {
        return jdbc.query("""
                SELECT s.target_state_id,t.task_id
                FROM integration_tasks t JOIN target_state s USING (target,resource_key)
                WHERE t.target=? AND (s.lease_until IS NULL OR s.lease_until<=clock_timestamp())
                  AND ((t.status IN ('PENDING','RETRYING') AND t.task_id=s.active_task_id
                        AND t.next_attempt_at<=clock_timestamp()
                        AND (s.remote_serialization_key IS NOT NULL OR (? AND t.target='ACCOUNTING')
                            OR (? AND t.target='MOODLE')))
                     OR (t.status='PROCESSING' AND t.lease_until<=clock_timestamp()))
                ORDER BY t.next_attempt_at,t.task_id LIMIT 50
                """, (row, index) -> new Candidate(row.getObject(1, UUID.class), row.getObject(2, UUID.class)),
                target, accountingConfigured, moodleInstance != null);
    }

    public Claim claim(Candidate candidate, String owner) {
        return transactions.execute(tx -> {
            var target = lockTarget(candidate, true);
            if (target == null) return null;
            var task = lockTask(candidate);
            var now = now();
            if (task == null || live(target.lease(), now)) return null;
            boolean expired = "PROCESSING".equals(task.status()) && task.lease() != null && !live(task.lease(), now);
            if (expired && !matches(target, task)) {
                supersede(candidate, task, now);
                return null;
            }
            if (!matches(target, task)) return null;
            if (expired) {
                jdbc.update("""
                        UPDATE integration_tasks SET status='PENDING',lease_owner=NULL,lease_until=NULL,claim_token=NULL,
                            updated_at=? WHERE task_id=?
                        """, now, candidate.taskId());
                clearLease(candidate.targetId(), task.token());
                audit(candidate, task, "INTEGRATION_LEASE_RECOVERED", "PENDING", "LEASE_EXPIRED",
                        task.attempts(), now);
            }
            boolean mappedTarget = moodleInstance != null && target.name().equals("MOODLE");
            Pair pair = mappedTarget ? mappings.lockVerifiedPair(moodleInstance, task.payload()) : null;
            String remoteKey = target.remoteKey();
            if (mappedTarget) remoteKey = pair == null ? null : pair.remoteKey(moodleInstance);
            if (accountingConfigured && "ACCOUNTING".equals(target.name())) remoteKey = target.resource();
            // The lease and deadline use database time after any mapping-row wait.
            now = now();
            if ((!expired && !List.of("PENDING", "RETRYING").contains(task.status()))
                    || task.due().isAfter(now) || (!mappedTarget && remoteKey == null)
                    || !reserve(target.name(), remoteKey, now, false)) {
                if (expired) publish(candidate, target, task, "PENDING", null, now);
                return null;
            }
            var lease = now.plusSeconds(60);
            var token = UUID.randomUUID();
            jdbc.update("""
                    UPDATE target_state SET lease_owner=?,lease_until=?,claim_token=?,remote_serialization_key=?
                    WHERE target_state_id=?
                    """, owner, lease, token, remoteKey, candidate.targetId());
            jdbc.update("""
                    UPDATE integration_tasks SET status='PROCESSING',lease_owner=?,lease_until=?,claim_token=?,
                        updated_at=? WHERE task_id=?
                    """, owner, lease, token, now, candidate.taskId());
            publish(candidate, target, task, "PROCESSING", null, now);
            return new Claim(candidate, token, target.name(), target.resource(), remoteKey, task.version(),
                    task.payload(), task.attempts(), pair, mappedTarget && pair == null);
        });
    }

    private boolean reserve(String target, String remoteKey, OffsetDateTime now, boolean reconciliation) {
        if (!tryLock("slots", target) || (remoteKey != null && !tryLock("remote", target + ":" + remoteKey))) return false;
        // Keep a slot available for newly due Moodle work. While it is queued, let one probe run alongside it.
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT count(*)<4 AND count(*) FILTER (WHERE remote_serialization_key=?::text)=0
                  AND (NOT ? OR count(*) FILTER (WHERE lease_owner LIKE 'reconcile:%') < CASE WHEN EXISTS (
                      SELECT 1 FROM integration_tasks pending JOIN target_state head ON head.active_task_id=pending.task_id
                      WHERE pending.target='MOODLE' AND pending.status IN ('PENDING','RETRYING')
                        AND pending.next_attempt_at<=?
                  ) THEN 1 ELSE 3 END)
                FROM target_state WHERE target=? AND lease_until>?
                """, Boolean.class, remoteKey, reconciliation && "MOODLE".equals(target), now, target, now));
    }

    private boolean tryLock(String scope, String key) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(hashtextextended(?,0))",
                Boolean.class, "sdu:integration:worker:" + scope + ":" + key));
    }

    public boolean debit(Claim claim) {
        return Boolean.TRUE.equals(transactions.execute(tx -> {
            var locked = validate(claim);
            if (locked == null || locked.task().attempts() != claim.priorAttempts()
                    || claim.priorAttempts() >= IntegrationRetry.MAX_ATTEMPTS) return false;
            int attempts = claim.priorAttempts() + 1;
            var now = locked.now();
            // Persist a recovery schedule with the debit because a request may escape before completion.
            var due = attempts == IntegrationRetry.MAX_ATTEMPTS
                    ? now : now.plus(IntegrationRetry.delay(attempts, Duration.ZERO));
            jdbc.update("""
                    UPDATE integration_tasks SET attempts=?,total_attempts=total_attempts+1,last_attempt_at=?,
                        next_attempt_at=?,updated_at=? WHERE task_id=?
                    """, attempts, now, due, now, claim.candidate().taskId());
            audit(claim.candidate(), locked.task(), "INTEGRATION_ATTEMPT_DEBITED", "PROCESSING", null, attempts, now);
            return true;
        }));
    }

    public List<Candidate> reconciliationDue(String target) {
        return jdbc.query("""
                SELECT s.target_state_id,t.task_id FROM target_state s
                JOIN integration_tasks t ON t.task_id=s.active_task_id AND t.desired_version=s.desired_version
                WHERE s.target=? AND (s.lease_until IS NULL OR s.lease_until<=clock_timestamp())
                  AND t.status NOT IN ('PROCESSING','SUPERSEDED')
                  AND (s.next_reconcile_at<=clock_timestamp()
                    OR (s.next_reconcile_at IS NULL AND (s.target='MOODLE' OR t.status='FAILED')
                        AND s.updated_at+interval '30 seconds'<=clock_timestamp()))
                ORDER BY COALESCE(s.next_reconcile_at,s.updated_at+interval '30 seconds'),s.target_state_id LIMIT 50
                """, (row, index) -> new Candidate(row.getObject(1, UUID.class), row.getObject(2, UUID.class)), target);
    }

    public Claim claimReconciliation(Candidate candidate, String owner) {
        return transactions.execute(tx -> {
            var target = lockTarget(candidate, true);
            if (target == null) return null;
            var task = lockTask(candidate);
            if (task == null || !matches(target, task) || List.of("PROCESSING", "SUPERSEDED").contains(task.status())) {
                return null;
            }
            var pair = "MOODLE".equals(target.name()) && moodleInstance != null
                    ? mappings.lockVerifiedPair(moodleInstance, task.payload()) : null;
            var now = now();
            var due = target.reconcileAt();
            if (due == null && ("MOODLE".equals(target.name()) || "FAILED".equals(task.status()))) {
                due = target.updatedAt().plusSeconds(30);
            }
            if (live(target.lease(), now) || live(task.lease(), now) || due == null || due.isAfter(now)) return null;
            if ("MOODLE".equals(target.name()) && pair == null) {
                scheduleReconciliation(candidate, now.plusSeconds(30));
                return null;
            }
            var remoteKey = pair == null ? target.resource() : pair.remoteKey(moodleInstance);
            if (!reserve(target.name(), remoteKey, now, true)) return null;
            var token = UUID.randomUUID();
            var lease = now.plusSeconds(60);
            jdbc.update("""
                    UPDATE target_state SET lease_owner=?,lease_until=?,claim_token=?,remote_serialization_key=?
                    WHERE target_state_id=?
                    """, owner, lease, token, remoteKey, candidate.targetId());
            jdbc.update("UPDATE integration_tasks SET lease_owner=?,lease_until=?,claim_token=? WHERE task_id=?",
                    owner, lease, token, candidate.taskId());
            return new Claim(candidate, token, target.name(), target.resource(), remoteKey, task.version(),
                    task.payload(), task.attempts(), pair, false);
        });
    }

    public void reconcile(Claim claim, ReadBack observed) {
        transactions.executeWithoutResult(tx -> {
            var candidate = claim.candidate();
            var target = lockTarget(candidate, false);
            if (target == null) return;
            var task = lockTask(candidate);
            var now = now();
            if (!reconcileFence(claim, target, task, now)) {
                // A newer event may have replaced the desired head during an old read-back.
                clearReconciliationLease(claim);
                return;
            }
            if (claim.mapping() != null && observed.outcome() != ReadBackOutcome.UNVERIFIED) {
                var verified = mappings.lockVerifiedPair(moodleInstance, task.payload());
                now = now();
                if (!reconcileFence(claim, target, task, now)) return;
                if (!claim.mapping().sameIdentity(verified)) {
                    releaseReconciliation(claim, target, task, ReadBackOutcome.UNVERIFIED, now);
                    return;
                }
            }
            var result = observed;
            if ("ACCOUNTING".equals(target.name()) && observed.outcome() == ReadBackOutcome.MATCHED
                    && task.remoteReference() != null && !task.remoteReference().equals(observed.reference())) {
                result = new ReadBack(ReadBackOutcome.CONFLICT, "ACCOUNTING_ACCEPTANCE_CONFLICT", null);
            }
            if (result.outcome() != ReadBackOutcome.UNVERIFIED) {
                jdbc.update("UPDATE target_state SET last_verified_at=? WHERE target_state_id=?", now, candidate.targetId());
            }
            applyReadBack(candidate, target, task, result, now);
            releaseReconciliation(claim, target, task, result.outcome(), now);
        });
    }

    private boolean reconcileFence(Claim claim, Target target, Task task, OffsetDateTime now) {
        return task != null && matches(target, task) && task.version() == claim.version()
                && claim.token().equals(target.token()) && claim.token().equals(task.token())
                && live(target.lease(), now) && live(task.lease(), now)
                && Objects.equals(target.remoteKey(), claim.remoteKey());
    }

    private void applyReadBack(Candidate candidate, Target target, Task task, ReadBack result, OffsetDateTime now) {
        if ("FAILED".equals(task.status()) && result.outcome() == ReadBackOutcome.MATCHED) {
            jdbc.update("""
                    UPDATE integration_tasks SET status='SUCCESS',updated_at=?,completed_at=?,
                        last_error_code=NULL,error_category=NULL,remote_reference=COALESCE(?,remote_reference)
                    WHERE task_id=?
                    """, now, now, result.reference(), candidate.taskId());
            publish(candidate, target, task, "SUCCESS", null, now);
            reconciliationAudit(candidate, task, "INTEGRATION_RECONCILED", "SUCCESS", result, now);
        } else if ("FAILED".equals(task.status()) && "ACCOUNTING".equals(target.name())
                && result.outcome() == ReadBackOutcome.CONFLICT) {
            jdbc.update("""
                    UPDATE integration_tasks SET status='FAILED_NONRETRYABLE',updated_at=?,completed_at=?,
                        last_error_code=?,error_category='NONRETRYABLE' WHERE task_id=?
                    """, now, now, result.code(), candidate.taskId());
            publish(candidate, target, task, "FAILED_NONRETRYABLE", result.code(), now);
            reconciliationAudit(candidate, task, "INTEGRATION_INTEGRITY_INCIDENT", "FAILED_NONRETRYABLE", result, now);
        } else if ("SUCCESS".equals(task.status()) && "MOODLE".equals(target.name())
                && result.outcome() == ReadBackOutcome.MISMATCH) {
            jdbc.update("""
                    UPDATE integration_tasks SET status='PENDING',next_attempt_at=?,attempts=0,
                        retry_cycle=retry_cycle+1,updated_at=?,completed_at=NULL WHERE task_id=?
                    """, now, now, candidate.taskId());
            publish(candidate, target, task, "PENDING", null, now);
            reconciliationAudit(candidate, task, "INTEGRATION_DRIFT_VERIFIED", "PENDING", result, now);
        } else if ("ACCOUNTING".equals(target.name()) && result.outcome() == ReadBackOutcome.CONFLICT) {
            reconciliationAudit(candidate, task, "INTEGRATION_INTEGRITY_INCIDENT", task.status(), result, now);
        }
    }

    private void reconciliationAudit(Candidate candidate, Task task, String action, String status,
                                     ReadBack evidence, OffsetDateTime now) {
        jdbc.update("""
                INSERT INTO integration_audit(audit_id,task_id,event_id,actor,action,reason,correlation_id,outcome,
                    metadata,created_at)
                SELECT gen_random_uuid(),t.task_id,t.event_id,'service:integration-reconcile',?,?,t.correlation_id,?,
                    jsonb_build_object('priorStatus',?::text,'priorErrorCode',?::text,
                        'priorAttempts',?::int,'totalAttempts',t.total_attempts,'priorRetryCycle',?::int,
                        'desiredVersion',t.desired_version,'readBack',?::text),?
                FROM integration_tasks t WHERE t.task_id=?
                """, action, evidence.code(), status, task.status(), task.lastError(), task.attempts(),
                task.retryCycle(), evidence.outcome().name(), now, candidate.taskId());
    }

    private void releaseReconciliation(Claim claim, Target target, Task task, ReadBackOutcome outcome, OffsetDateTime now) {
        // A manual command may have replaced the due time while read-back was running.
        var candidate = claim.candidate();
        if (target.reconcileAt() == null || !target.reconcileAt().isAfter(target.lease().minusSeconds(60))) {
            boolean repeat = "MOODLE".equals(target.name()) || ("FAILED".equals(task.status())
                    && outcome != ReadBackOutcome.MATCHED && outcome != ReadBackOutcome.CONFLICT);
            scheduleReconciliation(candidate, repeat ? now.plusSeconds(30) : null);
        }
        clearReconciliationLease(claim);
    }

    private void clearReconciliationLease(Claim claim) {
        var candidate = claim.candidate();
        jdbc.update("""
                UPDATE integration_tasks SET lease_owner=NULL,lease_until=NULL,claim_token=NULL
                WHERE task_id=? AND claim_token=?
                """, candidate.taskId(), claim.token());
        clearLease(candidate.targetId(), claim.token());
    }

    private void scheduleReconciliation(Candidate candidate, OffsetDateTime due) {
        jdbc.update("UPDATE target_state SET next_reconcile_at=? WHERE target_state_id=?", due, candidate.targetId());
    }

    public boolean mayMutate(Claim claim) {
        return Boolean.TRUE.equals(transactions.execute(tx -> {
            var locked = validate(claim);
            if (locked == null || locked.task().attempts() != claim.priorAttempts() + 1) return false;
            if (claim.mapping() != null) {
                var current = mappings.lockVerifiedPair(moodleInstance, claim.payload());
                var now = now();
                if (!claim.mapping().sameIdentity(current) || !live(locked.task().lease(), now)
                        || !live(locked.target().lease(), now)) return false;
                mappings.freeze(current, claim.candidate().taskId(), now);
            }
            return true;
        }));
    }

    public void complete(Claim claim, Completion result) {
        var recorded = transactions.execute(tx -> {
            var locked = validate(claim);
            if (locked == null) return null;
            var task = locked.task();
            boolean exhausted = task.attempts() >= IntegrationRetry.MAX_ATTEMPTS;
            boolean localFailure = claim.mappingMissing() && result == Completion.MAPPING_MISSING;
            if (task.attempts() != claim.priorAttempts() + 1
                    && !(task.attempts() == claim.priorAttempts()
                    && (localFailure || (exhausted && result == Completion.EXHAUSTED)))) return null;
            var now = locked.now();
            if (claim.mapping() != null || localFailure) {
                var current = mappings.lockVerifiedPair(moodleInstance, claim.payload());
                now = now();
                if ((localFailure ? current != null : !claim.mapping().sameIdentity(current))
                        || !live(locked.task().lease(), now) || !live(locked.target().lease(), now)) return null;
            }
            var verified = result;
            if ("ACCOUNTING".equals(claim.target()) && result.reference() != null
                    && task.remoteReference() != null && !task.remoteReference().equals(result.reference())) {
                verified = new Completion(Outcome.NONRETRYABLE, "ACCOUNTING_ACCEPTANCE_CONFLICT", Duration.ZERO, null);
            }
            String status = switch (verified.outcome()) {
                case MATCHED -> "SUCCESS";
                case NONRETRYABLE -> "FAILED_NONRETRYABLE";
                case RETRYABLE -> exhausted ? "FAILED" : "RETRYING";
            };
            boolean retry = status.equals("RETRYING");
            var due = retry ? now.plus(IntegrationRetry.delay(task.attempts(), verified.retryFloor())) : now;
            jdbc.update("""
                    UPDATE integration_tasks SET status=?,next_attempt_at=?,updated_at=?,completed_at=?,
                        last_error_code=?,error_category=?,remote_reference=COALESCE(?,remote_reference),
                        lease_owner=NULL,lease_until=NULL,claim_token=NULL WHERE task_id=?
                    """, status, due, now, retry ? null : now, verified.code(),
                    verified.outcome() == Outcome.MATCHED ? null : verified.outcome().name(), verified.reference(),
                    claim.candidate().taskId());
            publish(claim.candidate(), locked.target(), task, status, verified.code(), now);
            audit(claim.candidate(), task, "INTEGRATION_TASK_COMPLETED", status, verified.code(), task.attempts(), now);
            if ("ACCOUNTING".equals(claim.target()) && accountingConflict(verified)) {
                audit(claim.candidate(), task, "INTEGRATION_INTEGRITY_INCIDENT", status, verified.code(),
                        task.attempts(), now);
            }
            clearLease(claim.candidate().targetId(), claim.token());
            if (verified.outcome() == Outcome.MATCHED) {
                jdbc.update("UPDATE target_state SET last_verified_at=? WHERE target_state_id=?",
                        now, claim.candidate().targetId());
            }
            return new RecordedCompletion(task, status, verified.code(), now);
        });
        if (recorded == null) return;
        if ("SUCCESS".equals(recorded.status())) {
            meters.timer("sdu.integration.sync.latency", "target", claim.target())
                    .record(Duration.between(recorded.task().createdAt(), recorded.time()));
        }
        LOG.atInfo().addKeyValue("correlationId", recorded.task().correlation())
                .addKeyValue("eventId", recorded.task().event()).addKeyValue("resourceId", claim.candidate().taskId())
                .addKeyValue("target", claim.target()).addKeyValue("errorCode", recorded.code())
                .addKeyValue("outcome", recorded.status()).log("Integration task completed");
    }

    private static boolean accountingConflict(Completion result) {
        if (result.outcome() != Outcome.NONRETRYABLE || result.code() == null) return false;
        return switch (result.code()) {
            case "ACCOUNTING_IDENTITY_CONFLICT", "ACCOUNTING_ACCEPTANCE_CONFLICT",
                 "IDEMPOTENCY_CONFLICT", "INVOICE_ALREADY_POSTED" -> true;
            default -> false;
        };
    }

    private Locked validate(Claim claim) {
        var candidate = claim.candidate();
        var target = lockTarget(candidate, false);
        if (target == null) return null;
        var task = lockTask(candidate);
        var now = now();
        if (task == null || !"PROCESSING".equals(task.status()) || !claim.token().equals(target.token())
                || !claim.token().equals(task.token()) || !live(target.lease(), now) || !live(task.lease(), now)) return null;
        if (!matches(target, task)) {
            supersede(candidate, task, now);
            return null;
        }
        return task.version() == claim.version() && Objects.equals(target.remoteKey(), claim.remoteKey())
                ? new Locked(target, task, now) : null;
    }

    private static boolean matches(Target target, Task task) {
        return task.id().equals(target.activeTask()) && task.version() == target.desiredVersion();
    }

    private static boolean live(OffsetDateTime lease, OffsetDateTime now) {
        return lease != null && lease.isAfter(now);
    }

    private void supersede(Candidate candidate, Task task, OffsetDateTime now) {
        jdbc.update("""
                UPDATE integration_tasks SET status='SUPERSEDED',updated_at=?,completed_at=?,
                    lease_owner=NULL,lease_until=NULL,claim_token=NULL WHERE task_id=?
                """, now, now, task.id());
        audit(candidate, task, "INTEGRATION_TASK_COMPLETED", "SUPERSEDED", null, task.attempts(), now);
        clearLease(candidate.targetId(), task.token());
    }

    private void clearLease(UUID targetId, UUID token) {
        jdbc.update("""
                UPDATE target_state SET lease_owner=NULL,lease_until=NULL,claim_token=NULL
                WHERE target_state_id=? AND claim_token=?
                """, targetId, token);
    }

    private void publish(Candidate candidate, Target target, Task task, String status, String code, OffsetDateTime now) {
        if (status.equals(target.status())) return;
        long version = Math.incrementExact(target.statusVersion());
        jdbc.update("UPDATE target_state SET sync_status=?,status_version=?,updated_at=? WHERE target_state_id=?",
                status, version, now, candidate.targetId());
        jdbc.update("UPDATE integration_tasks SET status_version=? WHERE task_id=?", version, candidate.taskId());
        outbox.enqueue(new IntegrationStatusOutbox.Status(candidate.targetId(), candidate.taskId(), task.event(),
                task.correlation(), target.name(), target.resource(), target.aggregate(), target.student(), target.term(),
                task.version(), version, status, code, now));
    }

    private void audit(Candidate candidate, Task task, String action, String outcome, String code, int attempts,
                       OffsetDateTime now) {
        jdbc.update("""
                INSERT INTO integration_audit(audit_id,task_id,event_id,actor,action,reason,correlation_id,outcome,
                    metadata,created_at)
                VALUES (gen_random_uuid(),?,?,'service:integration-worker',?,?,?,?,
                    jsonb_build_object('attempts',?::int,'retryCycle',?::int),?)
                """, candidate.taskId(), task.event(), action, code, task.correlation(), outcome, attempts,
                task.retryCycle(), now);
    }

    private Target lockTarget(Candidate candidate, boolean skipLocked) {
        return jdbc.query("""
                SELECT target,resource_key,remote_serialization_key,active_task_id,desired_version,status_version,
                    sync_status,source_aggregate_id,student_id,term_id,lease_until,claim_token,next_reconcile_at,updated_at
                FROM target_state WHERE target_state_id=? FOR UPDATE
                """ + (skipLocked ? " SKIP LOCKED" : ""), row -> row.next() ? new Target(row.getString(1), row.getString(2), row.getString(3),
                row.getObject(4, UUID.class), row.getLong(5), row.getLong(6), row.getString(7),
                row.getObject(8, UUID.class), row.getObject(9, UUID.class), row.getObject(10, UUID.class),
                row.getObject(11, OffsetDateTime.class), row.getObject(12, UUID.class),
                row.getObject(13, OffsetDateTime.class), row.getObject(14, OffsetDateTime.class)) : null, candidate.targetId());
    }

    private Task lockTask(Candidate candidate) {
        return jdbc.query("""
                SELECT task_id,event_id,correlation_id,desired_version,status,attempts,retry_cycle,next_attempt_at,
                    lease_until,claim_token,request_payload::text,remote_reference,last_error_code,created_at
                FROM integration_tasks WHERE task_id=? FOR UPDATE
                """, row -> row.next() ? new Task(row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                row.getObject(3, UUID.class), row.getLong(4), row.getString(5), row.getInt(6), row.getInt(7),
                row.getObject(8, OffsetDateTime.class), row.getObject(9, OffsetDateTime.class),
                row.getObject(10, UUID.class), row.getString(11), row.getString(12), row.getString(13),
                row.getObject(14, OffsetDateTime.class)) : null, candidate.taskId());
    }

    private OffsetDateTime now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
    }

    public enum Outcome { MATCHED, RETRYABLE, NONRETRYABLE }

    public enum ReadBackOutcome { MATCHED, MISMATCH, CONFLICT, UNVERIFIED }

    public record ReadBack(ReadBackOutcome outcome, String code, String reference) {}

    public record Completion(Outcome outcome, String code, Duration retryFloor, String reference) {
        public static final Completion EXHAUSTED = new Completion(Outcome.RETRYABLE, "LEASE_EXPIRED",
                Duration.ZERO, null);
        public static final Completion MAPPING_MISSING = new Completion(Outcome.NONRETRYABLE, "MAPPING_NOT_FOUND",
                Duration.ZERO, null);
    }

    public record Candidate(UUID targetId, UUID taskId) {}

    public record Claim(Candidate candidate, UUID token, String target, String resourceKey, String remoteKey,
                        long version, String payload, int priorAttempts, Pair mapping, boolean mappingMissing) {}

    private record Target(String name, String resource, String remoteKey, UUID activeTask, long desiredVersion,
                          long statusVersion, String status, UUID aggregate, UUID student, UUID term,
                          OffsetDateTime lease, UUID token, OffsetDateTime reconcileAt, OffsetDateTime updatedAt) {}

    private record Task(UUID id, UUID event, UUID correlation, long version, String status, int attempts, int retryCycle,
                        OffsetDateTime due, OffsetDateTime lease, UUID token, String payload, String remoteReference,
                        String lastError, OffsetDateTime createdAt) {}

    private record RecordedCompletion(Task task, String status, String code, OffsetDateTime time) {}

    private record Locked(Target target, Task task, OffsetDateTime now) {}
}
