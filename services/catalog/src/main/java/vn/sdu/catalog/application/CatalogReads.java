package vn.sdu.catalog.application;

import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.sdu.catalog.adapters.http.EnrollmentTermClient;
import vn.sdu.catalog.adapters.persistence.CatalogRepository;
import vn.sdu.catalog.adapters.persistence.CatalogRepository.Page;
import vn.sdu.catalog.adapters.persistence.CatalogRepository.SectionListing;
import vn.sdu.catalog.adapters.persistence.CatalogRepository.TermOption;
import vn.sdu.catalog.domain.CatalogRecords.Term;
import vn.sdu.catalog.domain.CatalogRecords.Course;

@Service
public class CatalogReads {
    private final CatalogRepository repository;
    private final ObjectProvider<EnrollmentTermClient> enrollment;

    public CatalogReads(CatalogRepository repository, ObjectProvider<EnrollmentTermClient> enrollment) {
        this.repository = repository;
        this.enrollment = enrollment;
    }

    public Page<Term> terms(boolean admin, long page, int size) {
        return repository.listTerms(admin, page, size);
    }

    public Page<Course> courses(long page, int size) {
        return repository.listCourses(page, size);
    }

    public Page<TermOption> termOptions(boolean finance, long page, int size) {
        return repository.listTermOptions(finance, page, size);
    }

    public Page<SectionListing> sections(UUID term, boolean admin, long page, int size) {
        return repository.listSections(term, admin, page, size)
                .orElseThrow(CatalogFailure.RESOURCE_NOT_FOUND::rejection);
    }

    public RegistrationStatus registrationStatus(UUID term, UUID correlation) {
        var local = repository.registrationPreparation(term)
                .orElseThrow(CatalogFailure.RESOURCE_NOT_FOUND::rejection);
        var localUpdatedAt = local.updatedAt().toInstant();
        if (!"DRAFT".equals(local.preparationStatus())) {
            var client = enrollment.getIfAvailable();
            if (client == null) throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
            var status = client.progress(term, correlation);
            if (status.isPresent()) {
                var remote = status.get();
                var reason = remote.lastErrorCode() == null ? local.lastErrorCode() : remote.lastErrorCode();
                var updatedAt = localUpdatedAt.isAfter(remote.updatedAt()) ? localUpdatedAt : remote.updatedAt();
                return new RegistrationStatus(term, local.preparationStatus(), remote.status(), remote.version(),
                        remote.expectedSections(), remote.receivedSections(), remote.closureId(), reason, updatedAt);
            }
            if (local.registrationVersion() != 0) throw CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
        }
        return new RegistrationStatus(term, local.preparationStatus(), null, 0, local.expectedSections(),
                0, null, local.lastErrorCode(), localUpdatedAt);
    }

    public record RegistrationStatus(UUID termId, String preparationStatus, String registrationStatus,
                                     long registrationVersion, int expectedSections, int receivedSections,
                                     UUID closureId, String lastErrorCode, Instant updatedAt) {}
}
