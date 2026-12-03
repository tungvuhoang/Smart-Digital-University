package vn.sdu.catalog.application;

import java.util.UUID;
import java.util.function.BiFunction;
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
        return execute(term, body, actor, "TERM_OPEN", enrollment::open);
    }

    public JsonNode close(UUID term, byte[] body, Actor actor) {
        return execute(term, body, actor, "TERM_CLOSE", enrollment::close);
    }

    private JsonNode execute(UUID term, byte[] body, Actor actor, String action, BiFunction<UUID, UUID, JsonNode> command) {
        JsonNode state;
        try {
            CatalogDraftInputs.publication(body);
            if (repository.findTerm(term).isEmpty()) throw CatalogFailure.RESOURCE_NOT_FOUND.rejection();
            state = command.apply(term, actor.correlationId());
        } catch (CatalogFailure.Rejected failure) {
            String outcome = switch (failure.code()) {
                case "DEPENDENCY_UNAVAILABLE", "CONCURRENT_UPDATE_RETRY" -> "FAILED";
                default -> "REJECTED";
            };
            audit(term, actor, action, outcome, failure.code());
            throw failure;
        } catch (DataAccessException failure) {
            throw unavailable(actor);
        }
        audit(term, actor, action, "SUCCESS", null);
        return state;
    }

    private void audit(UUID term, Actor actor, String action, String outcome, String reason) {
        try {
            repository.addAudit(actor.issuer(), actor.subject(), action, term, actor.correlationId(), outcome, reason);
        } catch (DataAccessException failure) {
            throw unavailable(actor);
        }
    }

    private static CatalogFailure.Rejected unavailable(Actor actor) {
        LOG.warn("Catalog term lifecycle command unavailable correlationId={}", actor.correlationId());
        return CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection();
    }
}
