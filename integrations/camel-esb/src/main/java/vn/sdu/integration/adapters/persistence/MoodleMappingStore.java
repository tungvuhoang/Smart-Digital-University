package vn.sdu.integration.adapters.persistence;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.integration.domain.EventJson;

@Repository
public class MoodleMappingStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public MoodleMappingStore(JdbcTemplate jdbc, JdbcTransactionManager manager) {
        this.jdbc = jdbc;
        transactions = new TransactionTemplate(manager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transactions.setTimeout(3);
    }

    Pair lockVerifiedPair(String instance, String payload) {
        return verifiedPair(instance, payload, true);
    }

    public Pair verifiedPair(String instance, String payload) {
        return verifiedPair(instance, payload, false);
    }

    private Pair verifiedPair(String instance, String payload, boolean lock) {
        var data = EventJson.JSON.readTree(payload);
        var student = UUID.fromString(data.required("studentId").asString());
        var section = UUID.fromString(data.required("sectionId").asString());
        List<Mapping> verified = jdbc.query("""
                SELECT mapping_id,external_id,mapping_version,verified_at,first_remote_attempt_at
                FROM external_mappings
                WHERE target_instance_id=? AND status='VERIFIED' AND verified_at IS NOT NULL
                  AND ((entity_type='SECTION' AND internal_id=?) OR (entity_type='STUDENT' AND internal_id=?))
                ORDER BY entity_type
                """ + (lock ? " FOR UPDATE" : ""), (row, index) -> new Mapping(row.getObject(1, UUID.class), row.getLong(2), row.getLong(3),
                row.getObject(4, OffsetDateTime.class), row.getObject(5, OffsetDateTime.class)),
                instance, section, student);
        return verified.size() == 2 ? new Pair(verified.get(1), verified.get(0)) : null;
    }

    void freeze(Pair pair, UUID taskId, OffsetDateTime now) {
        jdbc.update("""
                UPDATE external_mappings SET first_remote_attempt_at=?,updated_at=?
                WHERE mapping_id IN (?,?) AND first_remote_attempt_at IS NULL
                """, now, now, pair.student().id(), pair.section().id());
        jdbc.update("""
                UPDATE integration_tasks SET mapping_version=jsonb_build_object('student',?::bigint,'section',?::bigint)
                WHERE task_id=?
                """, pair.student().version(), pair.section().version(), taskId);
    }

    public Mapping saveVerified(String instance, Entity entity, UUID internalId, long externalId, Long ifMatch,
                                String actor, String reason, UUID correlationId) {
        try {
            return transactions.execute(tx -> {
                var previous = findMapping(instance, entity, internalId, true);
                checkPrecondition(previous, ifMatch);
                var verifiedAt = jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
                final UUID id;
                final long version;
                if (previous == null) {
                    id = UUID.randomUUID();
                    version = 1L;
                    jdbc.update("""
                            INSERT INTO external_mappings(mapping_id,target_instance_id,entity_type,internal_id,external_id,
                                mapping_version,status,verified_at,created_at,updated_at)
                            VALUES (?,?,?,?,?,1,'VERIFIED',?,?,?)
                            """, id, instance, entity.name(), internalId, externalId, verifiedAt, verifiedAt, verifiedAt);
                } else {
                    id = previous.id();
                    version = Math.incrementExact(previous.version());
                    jdbc.update("""
                            UPDATE external_mappings SET external_id=?,mapping_version=?,status='VERIFIED',
                                verified_at=?,updated_at=? WHERE mapping_id=?
                            """, externalId, version, verifiedAt, verifiedAt, id);
                }
                jdbc.update("""
                        INSERT INTO integration_audit(audit_id,actor,action,reason,correlation_id,outcome,metadata,created_at)
                        VALUES (gen_random_uuid(),?,?,?,?,'VERIFIED',
                            jsonb_build_object('mappingId',?::uuid,'mappingVersion',?::bigint),?)
                        """, actor, previous == null ? "INTEGRATION_MAPPING_CREATED" : "INTEGRATION_MAPPING_CORRECTED",
                        reason, correlationId, id, version, verifiedAt);
                return new Mapping(id, externalId, version, verifiedAt, null);
            });
        } catch (DuplicateKeyException conflict) {
            throw new Conflict("MAPPING_CONFLICT");
        }
    }

    public void checkPrecondition(String instance, Entity entity, UUID internalId, Long ifMatch) {
        checkPrecondition(findMapping(instance, entity, internalId, false), ifMatch);
    }

    private Mapping findMapping(String instance, Entity entity, UUID internalId, boolean lock) {
        return jdbc.query("""
                SELECT mapping_id,external_id,mapping_version,verified_at,first_remote_attempt_at
                FROM external_mappings WHERE target_instance_id=? AND entity_type=? AND internal_id=?
                """ + (lock ? " FOR UPDATE" : ""), row -> row.next()
                ? new Mapping(row.getObject(1, UUID.class), row.getLong(2), row.getLong(3),
                row.getObject(4, OffsetDateTime.class), row.getObject(5, OffsetDateTime.class)) : null,
                instance, entity.name(), internalId);
    }

    private static void checkPrecondition(Mapping previous, Long ifMatch) {
        if (previous == null) {
            if (ifMatch != null) throw new Conflict("VERSION_MISMATCH");
            return;
        }
        if (ifMatch == null) throw new Conflict("PRECONDITION_REQUIRED");
        if (ifMatch != previous.version()) throw new Conflict("VERSION_MISMATCH");
        if (previous.frozenAt() != null) throw new Conflict("IMMUTABLE_RESOURCE");
    }

    public enum Entity { STUDENT, SECTION }

    public record Mapping(UUID id, long externalId, long version, OffsetDateTime verifiedAt, OffsetDateTime frozenAt) {}

    public record Pair(Mapping student, Mapping section) {
        String remoteKey(String instance) {
            return instance + ":" + student.externalId() + ":" + section.externalId();
        }

        boolean sameIdentity(Pair current) {
            return current != null && sameMapping(student, current.student) && sameMapping(section, current.section);
        }

        private static boolean sameMapping(Mapping expected, Mapping current) {
            return expected.id().equals(current.id()) && expected.version() == current.version()
                    && expected.externalId() == current.externalId();
        }
    }

    public static final class Conflict extends RuntimeException {
        Conflict(String code) {
            super(code);
        }
    }
}
