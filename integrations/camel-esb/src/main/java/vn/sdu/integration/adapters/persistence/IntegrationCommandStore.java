package vn.sdu.integration.adapters.persistence;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.integration.domain.EventJson;

@Repository
public class IntegrationCommandStore {
    private static final String REPLAY = "INTEGRATION_TASK_REPLAY";
    private static final String RECONCILE = "INTEGRATION_RECONCILE_SCHEDULED";
    private static final System.Logger LOG = System.getLogger(IntegrationCommandStore.class.getName());
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final IntegrationViews views;
    private final IntegrationStatusOutbox outbox;
    private final MoodleMappingStore mappings;
    private final String moodleInstance;

    public IntegrationCommandStore(JdbcTemplate jdbc, JdbcTransactionManager manager, IntegrationViews views,
                                   IntegrationStatusOutbox outbox, MoodleMappingStore mappings,
                                   @Value("${MOODLE_INSTANCE_ID:moodle-demo}") String moodleInstance) {
        this.jdbc = jdbc;
        this.views = views;
        this.outbox = outbox;
        this.mappings = mappings;
        this.moodleInstance = moodleInstance;
        transactions = new TransactionTemplate(manager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public String replayResult(Identity identity, String hash) {
        return jdbc.query("""
                SELECT request_hash,response_status,response_body::text,response_headers->>'Content-Type'
                FROM idempotency_requests
                WHERE principal_issuer=? AND principal_subject=? AND http_method='POST'
                    AND resource_path=? AND idempotency_key=?
                """, row -> {
            if (!row.next()) return null;
            if (!hash.equals(row.getString(1))) throw new Rejected(409, "IDEMPOTENCY_KEY_REUSED");
            if (row.getInt(2) != 202 || row.getString(3) == null || !"application/json".equals(row.getString(4))) {
                throw new IllegalStateException("Incomplete Integration replay result");
            }
            return row.getString(3);
        }, identity.actor.issuer, identity.actor.subject, path(identity.id), identity.key);
    }

    public ReplayCandidate replayCandidate(UUID id) {
        return candidate(id, false);
    }

    private ReplayCandidate candidate(UUID id, boolean lock) {
        return jdbc.query("""
                SELECT t.target,t.resource_key,t.desired_version,t.status,t.last_error_code,t.remote_reference,
                    t.request_payload::text,t.status_version,s.desired_version,s.active_task_id,t.event_id
                FROM integration_tasks t JOIN target_state s ON s.target=t.target AND s.resource_key=t.resource_key
                WHERE t.task_id=?
                """ + (lock ? " FOR UPDATE OF t" : ""), row -> row.next()
                ? new ReplayCandidate(row.getString(1), row.getString(2), row.getLong(3), row.getString(4),
                row.getString(5), row.getString(6), row.getString(7), row.getLong(8), row.getLong(9),
                row.getObject(10, UUID.class), row.getObject(11, UUID.class)) : null, id);
    }

    public String replay(Identity identity, String hash, String reason, ReplayCandidate observed, Proof proof) {
        try {
            return transactions.execute(tx -> {
                limits();
                String existing = replayResult(identity, hash);
                if (existing != null) return existing;
                UUID claim = claim(identity, hash);
                if (claim == null) return replayResult(identity, hash);
                var route = candidate(identity.id, false);
                if (route == null) throw notFound();
                var head = head(route.target, route.key);
                var task = candidate(identity.id, true);
                if (task == null || head == null) throw notFound();
                if (task.version != head.version) throw new Rejected(409, "STALE_INTEGRATION_TASK");
                if (!identity.id.equals(head.task) || head.claim != null || !task.replayable()
                        || !task.equals(observed)) throw notReplayable();
                if (proof == null) throw notReplayable();
                if (proof.failure != null) throw proof.failure;
                if ("MOODLE".equals(task.target)) {
                    var pair = mappings.lockVerifiedPair(moodleInstance, task.payload);
                    if (proof.mapping == null || !proof.mapping.sameIdentity(pair)) throw notReplayable();
                }
                return recordReplay(identity, claim, reason, task, head);
            });
        } catch (Rejected rejection) {
            recordRejection(identity.actor, REPLAY, identity.id, null, reason, rejection);
            throw rejection;
        }
    }

    public void rejectReplay(Identity identity, String reason, Rejected rejection) {
        recordRejection(identity.actor, REPLAY, identity.id, null, reason, rejection);
    }

    private UUID claim(Identity identity, String hash) {
        try {
            return jdbc.query("""
                    INSERT INTO idempotency_requests(request_id,principal_issuer,principal_subject,http_method,
                        resource_path,idempotency_key,request_hash)
                    VALUES (gen_random_uuid(),?,?,'POST',?,?,?)
                    ON CONFLICT (principal_issuer,principal_subject,http_method,resource_path,idempotency_key)
                    DO NOTHING RETURNING request_id
                    """, row -> row.next() ? row.getObject(1, UUID.class) : null,
                    identity.actor.issuer, identity.actor.subject, path(identity.id), identity.key, hash);
        } catch (PessimisticLockingFailureException waiting) {
            throw new Rejected(409, "REQUEST_IN_PROGRESS");
        }
    }

    private String recordReplay(Identity identity, UUID claim, String reason, ReplayCandidate task, Head head) {
        var now = now();
        long version = Math.incrementExact(head.statusVersion);
        jdbc.update("""
                UPDATE integration_tasks SET status='PENDING',attempts=0,retry_cycle=retry_cycle+1,
                    next_attempt_at=?,updated_at=?,completed_at=NULL,last_error_code=NULL,error_category=NULL,
                    status_version=? WHERE task_id=?
                """, now, now, version, identity.id);
        jdbc.update("""
                UPDATE target_state SET sync_status='PENDING',status_version=?,updated_at=?
                WHERE target_state_id=?
                """, version, now, head.id);
        outbox.enqueue(new IntegrationStatusOutbox.Status(head.id, identity.id, task.event, identity.actor.correlation,
                task.target, task.key, head.source, head.student, head.term, task.version, version, "PENDING", null, now));
        audit(identity.actor, REPLAY, identity.id, task.event, reason, "SUCCESS",
                EventJson.JSON.createObjectNode().put("resourceId", identity.id.toString()).toString(), now);
        String body = EventJson.JSON.writeValueAsString(views.task(identity.id));
        // Return the same canonical JSON representation on the first response and later retries.
        return jdbc.queryForObject("""
                UPDATE idempotency_requests SET resource_id=?,response_status=202,response_body=?::jsonb,
                    response_headers='{"Content-Type":"application/json"}'::jsonb
                WHERE request_id=? RETURNING response_body::text
                """, String.class, identity.id, body, claim);
    }

    public Instant schedule(Actor actor, String target, String resourceKey, String reason) {
        try {
            return transactions.execute(tx -> {
                limits();
                var head = head(target, resourceKey);
                if (head == null) throw notFound();
                var now = now();
                jdbc.update("UPDATE target_state SET next_reconcile_at=? WHERE target_state_id=?", now, head.id);
                audit(actor, RECONCILE, head.task, null, reason, "SUCCESS",
                        EventJson.JSON.createObjectNode().put("resourceId", head.id.toString()).toString(), now);
                return now.toInstant();
            });
        } catch (Rejected rejection) {
            recordRejection(actor, RECONCILE, null, null, reason, rejection);
            throw rejection;
        }
    }

    public void rejectMapping(Actor actor, UUID resource, String reason, String code) {
        recordRejection(actor, "INTEGRATION_MAPPING_PUT", null, resource, reason, new Rejected(409, code));
    }

    private void recordRejection(Actor actor, String action, UUID task, UUID resource, String reason, Rejected error) {
        if (error.status == 503) return;
        try {
            transactions.executeWithoutResult(tx -> {
                limits();
                var existing = task == null ? null : views.task(task);
                var metadata = EventJson.JSON.createObjectNode().put("code", error.getMessage());
                var requested = resource == null ? task : resource;
                if (requested != null) metadata.put("resourceId", requested.toString());
                audit(actor, action, existing == null ? null : task, existing == null ? null : existing.eventId(),
                        reason, "REJECTED", metadata.toString(), now());
            });
        } catch (DataAccessException | TransactionException failure) {
            LOG.log(System.Logger.Level.ERROR, "Integration rejection audit unavailable ({0}, {1})",
                    action, actor.correlation);
            throw new Rejected(503, "DEPENDENCY_UNAVAILABLE");
        }
    }

    private void audit(Actor actor, String action, UUID task, UUID event, String reason, String outcome,
                       String metadata, OffsetDateTime now) {
        jdbc.update("""
                INSERT INTO integration_audit(audit_id,task_id,event_id,actor,action,reason,correlation_id,
                    outcome,metadata,created_at)
                VALUES (gen_random_uuid(),?,?,?,?,?,?,?,?::jsonb,?)
                """, task, event, actor.auditName(), action, reason, actor.correlation, outcome, metadata, now);
    }

    private Head head(String target, String resourceKey) {
        return jdbc.query("""
                SELECT target_state_id,active_task_id,desired_version,status_version,source_aggregate_id,
                    student_id,term_id,claim_token FROM target_state WHERE target=? AND resource_key=? FOR UPDATE
                """, row -> row.next() ? new Head(row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                row.getLong(3), row.getLong(4), row.getObject(5, UUID.class), row.getObject(6, UUID.class),
                row.getObject(7, UUID.class), row.getObject(8, UUID.class)) : null, target, resourceKey);
    }

    private void limits() {
        jdbc.execute("SET LOCAL lock_timeout='1s'");
        jdbc.execute("SET LOCAL statement_timeout='3s'");
    }

    private OffsetDateTime now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
    }

    private static String path(UUID id) {
        return "/api/v1/integrations/tasks/" + id + "/replay";
    }

    public static String hash(String reason) {
        return EventJson.hash(EventJson.JSON.createObjectNode().put("reason", reason).toString()
                .getBytes(StandardCharsets.UTF_8));
    }

    public static Rejected notReplayable() {
        return new Rejected(409, "INTEGRATION_NOT_REPLAYABLE");
    }

    private static Rejected notFound() {
        return new Rejected(404, "RESOURCE_NOT_FOUND");
    }

    public record Actor(String issuer, String subject, UUID correlation) {
        public String auditName() { return issuer + " " + subject; }
    }
    public record Identity(Actor actor, UUID id, String key) {}
    public record ReplayCandidate(String target, String key, long version, String status, String error, String reference,
                                  String payload, long statusVersion, long headVersion, UUID activeTask, UUID event) {
        public boolean replayable() { return Set.of("FAILED", "FAILED_NONRETRYABLE").contains(status); }
    }
    public record Proof(MoodleMappingStore.Pair mapping, Rejected failure) {}
    private record Head(UUID id, UUID task, long version, long statusVersion, UUID source, UUID student,
                        UUID term, UUID claim) {}

    public static final class Rejected extends RuntimeException {
        public final int status;
        public Rejected(int status, String code) {
            super(code);
            this.status = status;
        }
    }
}
