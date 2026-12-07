package vn.sdu.integration.adapters.persistence;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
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
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final IntegrationStatusOutbox outbox;
    private final MoodleMappingStore mappings;
    private final String moodleInstance;
    private final boolean accountingConfigured;

    public WorkerStore(JdbcTemplate jdbc, JdbcTransactionManager manager, IntegrationStatusOutbox outbox,
                       MoodleMappingStore mappings, ObjectProvider<MoodleClient> moodle,
                       @Value("${SDU_ACCOUNTING_SOAP_URL:}") String accountingEndpoint) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.mappings = mappings;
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
                    || !reserve(target.name(), remoteKey, now)) {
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

    private boolean reserve(String target, String remoteKey, OffsetDateTime now) {
        if (!tryLock("slots", target) || (remoteKey != null && !tryLock("remote", target + ":" + remoteKey))) return false;
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT count(*)<4 AND count(*) FILTER (WHERE remote_serialization_key=?::text)=0
                FROM target_state WHERE target=? AND lease_until>?
                """, Boolean.class, remoteKey, target, now));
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
        transactions.executeWithoutResult(tx -> {
            var locked = validate(claim);
            if (locked == null) return;
            var task = locked.task();
            boolean exhausted = task.attempts() >= IntegrationRetry.MAX_ATTEMPTS;
            boolean localFailure = claim.mappingMissing() && result == Completion.MAPPING_MISSING;
            if (task.attempts() != claim.priorAttempts() + 1
                    && !(task.attempts() == claim.priorAttempts()
                    && (localFailure || (exhausted && result == Completion.EXHAUSTED)))) return;
            var now = locked.now();
            if (claim.mapping() != null || localFailure) {
                var current = mappings.lockVerifiedPair(moodleInstance, claim.payload());
                now = now();
                if ((localFailure ? current != null : !claim.mapping().sameIdentity(current))
                        || !live(locked.task().lease(), now) || !live(locked.target().lease(), now)) return;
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
        });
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
                    sync_status,source_aggregate_id,student_id,term_id,lease_until,claim_token
                FROM target_state WHERE target_state_id=? FOR UPDATE
                """ + (skipLocked ? " SKIP LOCKED" : ""), row -> row.next() ? new Target(row.getString(1), row.getString(2), row.getString(3),
                row.getObject(4, UUID.class), row.getLong(5), row.getLong(6), row.getString(7),
                row.getObject(8, UUID.class), row.getObject(9, UUID.class), row.getObject(10, UUID.class),
                row.getObject(11, OffsetDateTime.class), row.getObject(12, UUID.class)) : null, candidate.targetId());
    }

    private Task lockTask(Candidate candidate) {
        return jdbc.query("""
                SELECT task_id,event_id,correlation_id,desired_version,status,attempts,retry_cycle,next_attempt_at,
                    lease_until,claim_token,request_payload::text,remote_reference
                FROM integration_tasks WHERE task_id=? FOR UPDATE
                """, row -> row.next() ? new Task(row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                row.getObject(3, UUID.class), row.getLong(4), row.getString(5), row.getInt(6), row.getInt(7),
                row.getObject(8, OffsetDateTime.class), row.getObject(9, OffsetDateTime.class),
                row.getObject(10, UUID.class), row.getString(11), row.getString(12)) : null, candidate.taskId());
    }

    private OffsetDateTime now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
    }

    public enum Outcome { MATCHED, RETRYABLE, NONRETRYABLE }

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
                          OffsetDateTime lease, UUID token) {}

    private record Task(UUID id, UUID event, UUID correlation, long version, String status, int attempts, int retryCycle,
                        OffsetDateTime due, OffsetDateTime lease, UUID token, String payload, String remoteReference) {}

    private record Locked(Target target, Task task, OffsetDateTime now) {}
}
