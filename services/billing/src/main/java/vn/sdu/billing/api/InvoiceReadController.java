package vn.sdu.billing.api;

import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import vn.sdu.billing.adapters.http.StudentIdentity;
import vn.sdu.billing.adapters.persistence.InvoiceReadRepository;
import vn.sdu.billing.adapters.persistence.InvoiceReadRepository.Ownership;
import vn.sdu.billing.adapters.persistence.InvoiceReadRepository.Page;
import vn.sdu.billing.application.BillingFailure;

@RestController
final class InvoiceReadController {
    private static final long MAX_PAGE = 9_007_199_254_740_991L;
    private static final Set<String> STATUSES = Set.of("DRAFT", "ISSUED", "PAID", "VOID");
    private final InvoiceReadRepository invoices;
    private final ObjectProvider<StudentIdentity> identity;

    InvoiceReadController(InvoiceReadRepository invoices, ObjectProvider<StudentIdentity> identity) {
        this.invoices = invoices;
        this.identity = identity;
    }

    @GetMapping("/api/v1/invoices/me")
    Mono<Page> own(@AuthenticationPrincipal Jwt caller, ServerWebExchange exchange) {
        var filter = filter(exchange, false);
        return Mono.fromSupplier(() -> {
            var student = identity.getIfAvailable();
            if (student == null) throw BillingFailure.DEPENDENCY_UNAVAILABLE.rejection();
            UUID id = student.resolve(caller, BillingHttp.correlationId(exchange));
            return invoices.list(id, filter.term(), filter.status(), filter.page(), filter.size());
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/api/v1/admin/invoices")
    Mono<Page> finance(ServerWebExchange exchange) {
        var filter = filter(exchange, true);
        return Mono.fromSupplier(() -> invoices.list(null, filter.term(), filter.status(), filter.page(), filter.size()))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/internal/v1/invoices/{id}/ownership")
    Mono<Ownership> ownership(@PathVariable("id") String invoiceId) {
        UUID id = BillingHttp.uuid(invoiceId);
        return Mono.fromSupplier(() -> {
            var ownership = invoices.ownership(id);
            if (ownership == null) throw BillingFailure.RESOURCE_NOT_FOUND.rejection();
            if ("PAID".equals(ownership.status()) != (ownership.paymentId() != null)) {
                throw BillingFailure.RESOURCE_INTEGRITY_BLOCKED.rejection();
            }
            return ownership;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private static Filter filter(ServerWebExchange exchange, boolean termRequired) {
        String term = parameter(exchange, "termId");
        if (termRequired && term == null) throw BillingFailure.INVALID_REQUEST.rejection();
        String status = parameter(exchange, "status");
        if (status != null && !STATUSES.contains(status)) throw BillingFailure.INVALID_REQUEST.rejection();
        long page = integer(parameter(exchange, "page"), 0, 0, MAX_PAGE);
        int size = (int) integer(parameter(exchange, "size"), 20, 1, 100);
        return new Filter(term == null ? null : BillingHttp.uuid(term), status, page, size);
    }

    private static String parameter(ServerWebExchange exchange, String key) {
        var values = exchange.getRequest().getQueryParams().get(key);
        if (values == null) return null;
        if (values.size() != 1 || values.getFirst() == null || values.getFirst().isEmpty()) {
            throw BillingFailure.INVALID_REQUEST.rejection();
        }
        return values.getFirst();
    }

    private static long integer(String input, int fallback, int min, long max) {
        if (input == null) return fallback;
        if (!input.matches("[0-9]{1,16}")) throw BillingFailure.INVALID_REQUEST.rejection();
        long result = Long.parseLong(input);
        if (result < min || result > max) throw BillingFailure.INVALID_REQUEST.rejection();
        return result;
    }

    @ExceptionHandler(BillingFailure.Rejected.class)
    ResponseEntity<BillingHttp.Error> rejected(BillingFailure.Rejected failure, ServerWebExchange exchange) {
        var status = HttpStatus.valueOf(failure.status());
        return ResponseEntity.status(status).body(BillingHttp.error(exchange, status, failure.code()));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<BillingHttp.Error> dependencyUnavailable(DataAccessException failure, ServerWebExchange exchange) {
        return rejected(BillingFailure.DEPENDENCY_UNAVAILABLE.rejection(), exchange);
    }

    private record Filter(UUID term, String status, long page, int size) {}
}
