package vn.sdu.catalog.application;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import tools.jackson.databind.JsonNode;
import vn.sdu.catalog.adapters.http.EnrollmentTermClient;
import vn.sdu.catalog.adapters.persistence.CatalogRepository;
import vn.sdu.catalog.application.CatalogDraftCommands.Actor;

public final class CatalogOpenTerm {
    private static final Logger LOG = LoggerFactory.getLogger(CatalogOpenTerm.class);
    private final CatalogRepository repository;
    private final EnrollmentTermClient enrollment;

    public CatalogOpenTerm(CatalogRepository repository, EnrollmentTermClient enrollment) {
        this.repository = repository;
        this.enrollment = enrollment;
    }

    public JsonNode open(UUID term, byte[] body, Actor actor) {
        JsonNode state;
        try {
            CatalogDraftInputs.publication(body);
            if (repository.findTerm(term).isEmpty()) throw CatalogFailure.RESOURCE_NOT_FOUND.rejection();
            state = enrollment.open(term, actor.correlationId());
        } catch (CatalogFailure.Rejected failure) {
            String outcome = "DEPENDENCY_UNAVAILABLE".equals(failure.code()) ? "FAILED" : "REJECTED";
            audit(term, actor, outcome, failure.code());
            throw failure;
        } catch (DataAccessException failure) {
            throw unavailable(actor);
        }
        audit(term, actor, "SUCCESS", null);
        return state;
    }

    private void audit(UUID term, Actor actor, String outcome, String reason) {
        try {
            repository.addAudit(actor.issuer(), actor.subject(), "TERM_OPEN", term, actor.correlationId(), outcome, reason);
        } catch (DataAccessException failure) {
            throw unavailable(actor);
        }
    }

    private static CatalogFailure.Rejected unavailable(Actor actor) {
        LOG.warn("Catalog term open unavailable correlationId={}", actor.correlationId());
        return CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
    }
}
