package vn.sdu.enrollment.application;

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

    // Call after all required locks are held and the facts have been read again.
    public void validateLocked(Evidence evidence, TermState term, LockedSection section) {
        var decision = repository.clock().toInstant();
        RegistrationValidation.validateLocked(evidence, decision, System.nanoTime(), term, section);
    }
}
