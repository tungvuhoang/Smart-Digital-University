package vn.sdu.catalog.application;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.catalog.adapters.persistence.CatalogRepository;
import vn.sdu.catalog.domain.CatalogRecords.Course;
import vn.sdu.catalog.domain.CatalogRecords.Term;

public final class CatalogDraftCommands {
    private static final long MAX_VERSION = 9_007_199_254_740_991L;
    private static final Pattern ETAG = Pattern.compile("\"[1-9][0-9]*\"");
    private static final System.Logger LOGGER = System.getLogger(CatalogDraftCommands.class.getName());
    private final CatalogRepository repository;
    private final TransactionTemplate transaction;

    public CatalogDraftCommands(CatalogRepository repository, PlatformTransactionManager manager) {
        this.repository = repository;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Term createTerm(byte[] raw, Actor actor) {
        return audited("TERM_CREATE", null, actor, Term::id, () -> {
            var input = CatalogDraftInputs.term(raw, true);
            verifyDates(input.openAt(), input.closeAt(), input.paymentDueAt());
            return repository.insertTerm(UUID.randomUUID(), input.code(), input.name(), input.openAt(),
                    input.closeAt(), input.paymentDueAt()).orElseThrow(CatalogFailure.DUPLICATE_CODE::rejection);
        });
    }

    public Term patchTerm(UUID id, List<String> match, byte[] raw, Actor actor) {
        return audited("TERM_UPDATE", id, actor, Term::id, () -> {
            String etag = ifMatch(match);
            var input = CatalogDraftInputs.term(raw, false);
            var current = repository.lockTerm(id).orElseThrow(CatalogFailure.RESOURCE_NOT_FOUND::rejection);
            long version = nextVersion(current.version(), etag);
            if (!"DRAFT".equals(current.preparationStatus())) {
                throw CatalogFailure.IMMUTABLE_RESOURCE.rejection();
            }
            var open = supplied(input.openAt(), current.openAt());
            var close = supplied(input.closeAt(), current.closeAt());
            var due = supplied(input.paymentDueAt(), current.paymentDueAt());
            verifyDates(open, close, due);
            return repository.updateTerm(id, supplied(input.name(), current.name()), open, close, due, version);
        });
    }

    public Course createCourse(byte[] raw, Actor actor) {
        return audited("COURSE_CREATE", null, actor, Course::id, () -> {
            var input = CatalogDraftInputs.course(raw, true);
            return repository.insertCourse(UUID.randomUUID(), input.code(), input.name(), input.defaultCredits())
                    .orElseThrow(CatalogFailure.DUPLICATE_CODE::rejection);
        });
    }

    public Course patchCourse(UUID id, List<String> match, byte[] raw, Actor actor) {
        return audited("COURSE_UPDATE", id, actor, Course::id, () -> {
            String etag = ifMatch(match);
            var input = CatalogDraftInputs.course(raw, false);
            var current = repository.lockCourse(id).orElseThrow(CatalogFailure.RESOURCE_NOT_FOUND::rejection);
            long version = nextVersion(current.version(), etag);
            String code = supplied(input.code(), current.code());
            if (!current.code().equals(code) && repository.hasPublishedSection(id)) {
                throw CatalogFailure.IMMUTABLE_RESOURCE.rejection();
            }
            try {
                return repository.updateCourse(id, code, supplied(input.name(), current.name()),
                        supplied(input.defaultCredits(), current.defaultCredits()), version);
            } catch (DuplicateKeyException conflict) {
                throw CatalogFailure.DUPLICATE_CODE.rejection();
            }
        });
    }

    private <T> T audited(String action, UUID knownId, Actor actor, Function<T, UUID> id, Supplier<T> mutation) {
        try {
            return transaction.execute(state -> {
                T response = mutation.get();
                audit(action, id.apply(response), actor, "SUCCESS", null);
                return response;
            });
        } catch (CatalogFailure.Rejected business) {
            try {
                transaction.executeWithoutResult(state -> audit(action, knownId, actor, "REJECTED", business.code()));
            } catch (DataAccessException | TransactionException failure) {
                throw operationalFailure(action, actor, failure);
            }
            throw business;
        } catch (DataAccessException | TransactionException failure) {
            throw operationalFailure(action, actor, failure);
        }
    }

    private void audit(String action, UUID id, Actor actor, String outcome, String reason) {
        repository.addAudit(actor.issuer(), actor.subject(), action, id, actor.correlationId(), outcome, reason);
    }

    private static CatalogFailure.Rejected operationalFailure(String action, Actor actor, RuntimeException failure) {
        var code = switch (failure) {
            case CannotCreateTransactionException ignored -> CatalogFailure.DEPENDENCY_UNAVAILABLE;
            case DataAccessResourceFailureException ignored -> CatalogFailure.DEPENDENCY_UNAVAILABLE;
            case PessimisticLockingFailureException ignored -> CatalogFailure.CONCURRENT_UPDATE_RETRY;
            default -> CatalogFailure.INTERNAL_ERROR;
        };
        LOGGER.log(System.Logger.Level.ERROR, "action={0} correlationId={1} code={2}",
                action, actor.correlationId(), code.name());
        return code.rejection();
    }

    private static void verifyDates(OffsetDateTime open, OffsetDateTime close, OffsetDateTime due) {
        if (!open.isBefore(close) || !close.isBefore(due)) {
            throw CatalogFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        }
    }

    private static String ifMatch(List<String> values) {
        if (values == null || values.isEmpty()) {
            throw CatalogFailure.PRECONDITION_REQUIRED.rejection();
        }
        if (values.size() != 1 || !ETAG.matcher(values.getFirst()).matches()) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
        return values.getFirst();
    }

    private static long nextVersion(long version, String etag) {
        if (!("\"" + version + "\"").equals(etag)) {
            throw CatalogFailure.VERSION_MISMATCH.rejection();
        }
        if (version >= MAX_VERSION) {
            throw CatalogFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        }
        return Math.addExact(version, 1);
    }

    private static <T> T supplied(T value, T existing) {
        return value == null ? existing : value;
    }

    public record Actor(String issuer, String subject, UUID correlationId) {}
}
