package vn.sdu.catalog.adapters.messaging;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import vn.sdu.catalog.adapters.persistence.CatalogRepository;

final class TermLifecycleProjection implements InboxHandler {
    private static final String CONFLICT = "TERM_LIFECYCLE_CONFLICT";
    private final CatalogRepository repository;

    TermLifecycleProjection(CatalogRepository repository) {
        this.repository = repository;
    }

    @Override
    public void apply(InboxEvent event) {
        // The Inbox holds the term row lock and orders aggregate versions before calling the handler.
        var term = repository.findTerm(event.termId()).orElseThrow(() -> new Rejected("UNKNOWN_LIFECYCLE_TERM"));
        if (event.version() < term.registrationVersion()) return;
        var data = event.data();
        String status = data.required("status").asString();
        UUID closure = data.required("closureId").isNull() ? null : UUID.fromString(data.required("closureId").asString());
        var open = Instant.parse(data.required("registrationOpenAt").asString());
        var close = Instant.parse(data.required("registrationCloseAt").asString());
        var due = Instant.parse(data.required("paymentDueAt").asString());
        if (!"PREPARED".equals(term.preparationStatus()) || !open.equals(term.openAt().toInstant())
                || !close.equals(term.closeAt().toInstant()) || !due.equals(term.paymentDueAt().toInstant())
                || !UUID.fromString(data.required("feePolicyId").asString()).equals(term.feePolicyId())) {
            throw new Rejected(CONFLICT);
        }

        var ready = Instant.parse(data.required("readyAt").asString());
        if (!data.required("openedAt").isNull()) {
            var opened = Instant.parse(data.required("openedAt").asString());
            if (opened.isBefore(ready) || opened.isBefore(open) || !opened.isBefore(close)) throw new Rejected(CONFLICT);
        }
        if (!data.required("closedAt").isNull()) {
            var closed = Instant.parse(data.required("closedAt").asString());
            if (closed.isBefore(ready) || closed.isBefore(close)) throw new Rejected(CONFLICT);
        }

        if (event.version() == term.registrationVersion()) {
            if (!status.equals(term.registrationStatus()) || !Objects.equals(closure, term.closureId())) {
                throw new Rejected(CONFLICT);
            }
            return;
        }
        if ("CLOSED".equals(term.registrationStatus()) || ("OPEN".equals(term.registrationStatus()) && "READY".equals(status))) {
            throw new Rejected(CONFLICT);
        }
        repository.projectTermLifecycle(term.id(), status, event.version(), closure);
    }
}
