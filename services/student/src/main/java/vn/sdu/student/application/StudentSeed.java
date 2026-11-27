package vn.sdu.student.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.student.adapters.persistence.StudentRepository;
import vn.sdu.student.domain.Student;
import vn.sdu.student.domain.Student.Status;
import vn.sdu.student.domain.StudentSubject;

public final class StudentSeed {
    private static final long MAX_VERSION = 9_007_199_254_740_991L;
    private static final System.Logger LOGGER = System.getLogger(StudentSeed.class.getName());
    private static final JsonMapper JSON = new JsonMapper();
    private static final String SEED = "STUDENT_SEED";
    private final StudentRepository repository;
    private final Actor actor;
    private final TransactionTemplate transaction;

    public StudentSeed(StudentRepository repository, PlatformTransactionManager transactionManager, Actor actor) {
        this.repository = repository;
        this.actor = Objects.requireNonNull(actor);
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public boolean apply(Profile profile, UUID correlationId) {
        Objects.requireNonNull(profile);
        Objects.requireNonNull(correlationId);
        try {
            return transaction.execute(state -> applyInTransaction(profile, correlationId));
        } catch (Rejected rejected) {
            try {
                transaction.executeWithoutResult(state -> repository.addAudit(actor.issuer(), actor.subject(),
                        SEED, profile.id(), correlationId, "REJECTED", rejected.getMessage()));
            } catch (DataAccessException | TransactionException auditFailure) {
                logFailure(correlationId, "REJECTION_AUDIT_FAILED");
                auditFailure.addSuppressed(rejected);
                throw auditFailure;
            }
            throw rejected;
        } catch (DataAccessException | TransactionException failure) {
            logFailure(correlationId, "SEED_TRANSACTION_FAILED");
            throw failure;
        }
    }

    private boolean applyInTransaction(Profile profile, UUID correlationId) {
        var existing = repository.lockById(profile.id());
        if (existing.isEmpty()) {
            var createdAt = repository.clockTime();
            if (repository.insertIfAbsent(profile.asNewStudent(), createdAt)) {
                recordTransition(profile, null, 1, createdAt, correlationId, "STUDENT_CREATED");
                return true;
            }
            existing = repository.lockById(profile.id());
        }

        var student = existing.orElseThrow(() -> new Rejected("IDENTITY_OR_CODE_CONFLICT"));
        if (!student.issuer().equals(profile.issuer()) || !student.subject().equals(profile.subject())) {
            throw new Rejected("IDENTITY_CONFLICT");
        }
        if (student.status() == profile.status()) {
            return false;
        }
        if (student.version() >= MAX_VERSION) {
            throw new Rejected("STATUS_VERSION_LIMIT");
        }
        long version = Math.addExact(student.version(), 1);
        var at = repository.clockTime();
        repository.updateStatus(student.id(), profile.status(), version, at);
        recordTransition(profile, student.status(), version, at, correlationId, "STUDENT_STATUS_CHANGED");
        return true;
    }

    private void recordTransition(Profile profile, Status previous, long version, OffsetDateTime at,
                                  UUID correlationId, String action) {
        repository.addHistory(profile.id(), previous, profile.status(), version, at, actor.subject());
        var eventId = UUID.randomUUID();
        var body = statusEvent(profile, version, at, correlationId, eventId);
        repository.addStatusEvent(eventId, profile.id(), version, correlationId, at, body, sha256(body));
        repository.addAudit(actor.issuer(), actor.subject(), action, profile.id(), correlationId, "SUCCESS", null);
    }

    // These fixed, ASCII field names are in RFC 8785 order. Values are UUIDs, UTC, an enum,
    // fixed ASCII constants, null and safe integers, so no extra escaping or number normalization is needed.
    private static String statusEvent(Profile profile, long version, OffsetDateTime at, UUID correlationId,
                                      UUID eventId) {
        String id = profile.id().toString();
        var event = JSON.createObjectNode();
        event.put("aggregateId", id);
        event.put("aggregateType", "Student");
        event.put("aggregateVersion", version);
        event.putNull("causationId");
        event.put("correlationId", correlationId.toString());
        var data = event.putObject("data");
        data.put("status", profile.status().name());
        data.put("statusVersion", version);
        data.put("studentId", id);
        event.put("eventId", eventId.toString());
        event.put("eventType", "StudentStatusChanged.v1");
        event.put("occurredAt", at.toInstant().toString());
        event.put("producer", "student-service");
        return JSON.writeValueAsString(event);
    }

    private static String sha256(String canonical) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static void logFailure(UUID correlationId, String code) {
        LOGGER.log(System.Logger.Level.ERROR, "operation=student_seed correlationId={0} code={1}", correlationId, code);
    }

    private static String required(String value, int maximum, String field) {
        if (value == null || value.isBlank() || value.length() > maximum) {
            throw new IllegalArgumentException("Invalid " + field);
        }
        return value;
    }

    public record Actor(String issuer, String subject) {
        public Actor {
            required(issuer, 500, "actor issuer");
            required(subject, 255, "actor subject");
        }
    }

    public record Profile(UUID id, String issuer, String subject, String code, String fullName, String email,
                          Status status) {
        public Profile {
            Objects.requireNonNull(id);
            Objects.requireNonNull(status);
            required(issuer, 500, "issuer");
            if (!StudentSubject.isValid(subject)) {
                throw new IllegalArgumentException("Invalid subject");
            }
            required(code, 50, "code");
            required(fullName, 200, "full name");
            required(email, 254, "email");
        }

        Student asNewStudent() {
            return new Student(id, issuer, subject, code, fullName, email, status, 1);
        }
    }

    public static final class Rejected extends RuntimeException {
        private Rejected(String reason) {
            super(reason);
        }
    }
}
