package vn.sdu.enrollment.application;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.sdu.enrollment.adapters.persistence.TermOpenRepository;
import vn.sdu.enrollment.application.RegistrationValidation.Evidence;
import vn.sdu.enrollment.application.RegistrationValidation.LockedSection;
import vn.sdu.enrollment.application.RegistrationValidation.TermState;

@Component
public final class RegistrationDecision {
    private final TermOpenRepository repository;

    public RegistrationDecision(TermOpenRepository repository) {
        this.repository = repository;
    }

    // Use the authoritative resource read. SQL failures propagate to transaction handling.
    public void requireResources(UUID expectedTerm, UUID sectionTerm, boolean termPresent, Evidence evidence) {
        RegistrationValidation.requireResources(expectedTerm, sectionTerm, termPresent, evidence,
                () -> repository.clock().toInstant(), System::nanoTime);
    }

    void requireFresh(Evidence evidence) {
        RegistrationValidation.requireFresh(evidence, repository.clock().toInstant(), System.nanoTime());
    }

    // Call after all required locks are held and the facts have been read again.
    public void validateLocked(Evidence evidence, TermState term, LockedSection section) {
        validateLocked(evidence, term, section, false);
    }

    OffsetDateTime validateLocked(Evidence evidence, TermState term, LockedSection section, boolean integrityBlocked) {
        var decision = repository.clock();
        RegistrationValidation.validateLocked(evidence, decision.toInstant(), System.nanoTime(), term, section,
                integrityBlocked);
        return decision;
    }

    void rejectIncomplete(Evidence evidence, TermState term, RegistrationValidation.Failure failure) {
        var decision = repository.clock().toInstant();
        RegistrationValidation.requireFresh(evidence, decision, System.nanoTime());
        RegistrationValidation.requireOpen(term.status(), decision, term.openAt(), term.closeAt());
        throw failure.reject();
    }
}
