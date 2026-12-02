package vn.sdu.catalog.application;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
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
import vn.sdu.catalog.domain.CatalogRecords.Section;
import vn.sdu.catalog.domain.CatalogRecords.Slot;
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

    public SectionDetail createSection(byte[] raw, Actor actor) {
        return audited("SECTION_CREATE", null, actor, result -> result.section().id(), () -> {
            var input = CatalogDraftInputs.section(raw, true);
            lockDraftTerm(input.termId());
            var course = repository.findCourse(input.courseId()).orElseThrow(CatalogFailure.RESOURCE_NOT_FOUND::rejection);
            var section = repository.insertSection(UUID.randomUUID(), input.termId(), course, input.code(),
                    input.credits(), input.capacity()).orElseThrow(CatalogFailure.DUPLICATE_CODE::rejection);
            repository.replaceSlots(section.id(), input.slots());
            return new SectionDetail(section, input.slots());
        });
    }

    public SectionDetail patchSection(UUID id, List<String> match, byte[] raw, Actor actor) {
        return audited("SECTION_UPDATE", id, actor, result -> result.section().id(), () -> {
            String etag = ifMatch(match);
            var input = CatalogDraftInputs.section(raw, false);
            var termId = repository.findSection(id).orElseThrow(CatalogFailure.RESOURCE_NOT_FOUND::rejection).termId();
            lockDraftTerm(termId);
            var current = repository.lockSection(id).orElseThrow(CatalogFailure.RESOURCE_NOT_FOUND::rejection);
            long version = nextVersion(current.version(), etag);
            if (!"DRAFT".equals(current.publicationStatus())) {
                throw CatalogFailure.IMMUTABLE_RESOURCE.rejection();
            }
            var courseId = supplied(input.courseId(), current.courseId());
            String courseCode = current.courseCodeSnapshot();
            String courseName = current.courseNameSnapshot();
            if (!courseId.equals(current.courseId())) {
                var course = repository.findCourse(courseId).orElseThrow(CatalogFailure.RESOURCE_NOT_FOUND::rejection);
                courseCode = course.code();
                courseName = course.name();
            }
            var changes = new Section(id, termId, courseId, supplied(input.code(), current.code()), courseCode,
                    courseName, supplied(input.credits(), current.credits()), supplied(input.capacity(), current.capacity()),
                    current.publicationStatus(), current.snapshotHash(), current.publishedAt(), version);
            Section updated;
            try {
                updated = repository.updateDraftSection(changes);
            } catch (DuplicateKeyException conflict) {
                throw CatalogFailure.DUPLICATE_CODE.rejection();
            }
            if (input.slots() != null) {
                repository.replaceSlots(id, input.slots());
                return new SectionDetail(updated, input.slots());
            }
            return new SectionDetail(updated, repository.findSlots(id));
        });
    }

    public SectionDetail publishSection(UUID id, byte[] raw, Actor actor) {
        String action = "SECTION_PUBLISH";
        return execute(action, id, actor, () -> {
            CatalogDraftInputs.publication(raw);
            var termId = repository.findSection(id).orElseThrow(CatalogFailure.RESOURCE_NOT_FOUND::rejection).termId();
            var term = lockTerm(termId);
            var section = repository.lockSection(id).orElseThrow(CatalogFailure.RESOURCE_NOT_FOUND::rejection);
            if ("PUBLISHED".equals(section.publicationStatus())) {
                return new SectionDetail(section, repository.findSlots(id));
            }
            requireDraftTerm(term);
            var course = repository.lockCourse(section.courseId()).orElseThrow(CatalogFailure.RESOURCE_NOT_FOUND::rejection);
            var slots = repository.findSlots(id);
            CatalogDraftInputs.validateSortedSlots(slots);
            if (section.credits() < 1 || section.credits() > 6 || section.capacity() < 1 || section.capacity() > 1000) {
                throw CatalogFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
            }
            long version = incrementVersion(section.version());
            var at = repository.clockTime();
            var event = SectionPublishedEvent.create(section, course, slots, version, at, actor.correlationId());
            var published = repository.publishSection(id, course, version, event.snapshotHash(), at);
            repository.addSectionPublished(event.id(), published, actor.correlationId(), event.body(), event.bodyHash());
            audit(action, id, actor, "SUCCESS", null);
            return new SectionDetail(published, slots);
        });
    }

    public PrepareAccepted prepareTerm(UUID termId, byte[] raw, Actor actor) {
        String action = "TERM_PREPARE";
        return execute(action, termId, actor, () -> {
            CatalogDraftInputs.publication(raw);
            var term = lockTerm(termId);
            if (!"DRAFT".equals(term.preparationStatus())) {
                var job = repository.findJobForTerm(termId)
                        .orElseThrow(CatalogFailure.RESOURCE_INTEGRITY_BLOCKED::rejection);
                if ("PREPARING".equals(term.preparationStatus()) && "FAILED".equals(job.status())
                        && repository.retryFailedPreparation(job.id())) {
                    var original = repository.findPreparationOrigin(termId, job.id())
                            .orElseThrow(CatalogFailure.RESOURCE_INTEGRITY_BLOCKED::rejection);
                    repository.addAudit(actor.issuer(), actor.subject(), "TERM_PREPARE_RETRY", termId,
                            original.correlationId(), "SUCCESS", null, PreparationManifest.json(Map.of(
                                    "jobId", job.id().toString(), "requestCorrelationId", actor.correlationId().toString(),
                                    "originalActorIssuer", original.issuer(), "originalActorSubject", original.subject())));
                }
                return new PrepareAccepted(job.id(), termId, term.preparationStatus());
            }
            var sections = repository.findManifestSections(termId);
            if (sections.isEmpty() || sections.stream().anyMatch(section -> section.snapshotHash() == null)) {
                throw CatalogFailure.TERM_NOT_READY.rejection();
            }
            if (sections.size() > 1000) {
                throw CatalogFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
            }
            verifyDates(term.openAt(), term.closeAt(), term.paymentDueAt());
            var manifest = PreparationManifest.create(term, sections);
            String json = manifest.json();
            String hash = PreparationManifest.hash(json);
            UUID jobId = UUID.randomUUID();
            repository.lockManifest(termId, incrementVersion(term.version()), manifest.manifestVersion(), hash, json);
            repository.insertPreparationJob(jobId, termId, hash);
            repository.addAudit(actor.issuer(), actor.subject(), action, termId, actor.correlationId(),
                    "SUCCESS", null, PreparationManifest.jobMetadata(jobId));
            return new PrepareAccepted(jobId, termId, "PREPARING");
        });
    }

    private Term lockTerm(UUID termId) {
        return repository.lockTerm(termId).orElseThrow(CatalogFailure.RESOURCE_NOT_FOUND::rejection);
    }

    private void lockDraftTerm(UUID termId) {
        requireDraftTerm(lockTerm(termId));
    }

    private static void requireDraftTerm(Term term) {
        if (!"DRAFT".equals(term.preparationStatus()) || term.manifestVersion() != 0) {
            throw CatalogFailure.IMMUTABLE_RESOURCE.rejection();
        }
    }

    private <T> T audited(String action, UUID knownId, Actor actor, Function<T, UUID> id, Supplier<T> mutation) {
        return execute(action, knownId, actor, () -> {
            T response = mutation.get();
            audit(action, id.apply(response), actor, "SUCCESS", null);
            return response;
        });
    }

    private <T> T execute(String action, UUID knownId, Actor actor, Supplier<T> operation) {
        try {
            return transaction.execute(state -> operation.get());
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
        return incrementVersion(version);
    }

    static long incrementVersion(long version) {
        if (version >= MAX_VERSION) {
            throw CatalogFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        }
        return Math.addExact(version, 1);
    }

    private static <T> T supplied(T value, T existing) {
        return value == null ? existing : value;
    }

    public record Actor(String issuer, String subject, UUID correlationId) {}

    public record SectionDetail(Section section, List<Slot> slots) {}

    public record PrepareAccepted(UUID jobId, UUID termId, String preparationStatus) {}
}
