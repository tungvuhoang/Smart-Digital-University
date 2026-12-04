package vn.sdu.billing.api;

import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import vn.sdu.billing.adapters.http.EnrollmentAuthority;
import vn.sdu.billing.application.BillingFailure;
import vn.sdu.billing.application.FeePolicyCommands.Actor;
import vn.sdu.billing.application.FinalizationRequests;

@RestController
final class FinalizationController {
    private final FinalizationRequests requests;
    private final ObjectProvider<EnrollmentAuthority> authority;

    FinalizationController(FinalizationRequests requests, ObjectProvider<EnrollmentAuthority> authority) {
        this.requests = requests;
        this.authority = authority;
    }

    @PostMapping(path = "/api/v1/admin/terms/{id}/finalize-invoices", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<Accepted>> finalizeInvoices(@PathVariable("id") String id,
            @RequestBody(required = false) byte[] body, @AuthenticationPrincipal Jwt caller,
            ServerWebExchange exchange) {
        return Mono.fromSupplier(() -> {
            var actor = new Actor(caller.getClaimAsString("iss"), caller.getSubject(), BillingHttp.correlationId(exchange));
            var run = requests.request(BillingHttp.uuid(id), body, actor, authority::getIfAvailable);
            return ResponseEntity.accepted().body(new Accepted(run.runId(), run.termId(), run.closureId(), run.status()));
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/api/v1/admin/terms/{id}/finalization-status")
    Mono<Status> status(@PathVariable("id") String id, ServerWebExchange exchange) {
        return Mono.fromSupplier(() -> {
            var run = requests.status(BillingHttp.uuid(id), BillingHttp.correlationId(exchange));
            return new Status(run.runId(), run.termId(), run.status(), run.expectedRegistrationCount(),
                    run.loadedRegistrationCount(), run.issuedInvoiceCount(), run.voidInvoiceCount(),
                    run.lastErrorCode(), run.completedAt());
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @ExceptionHandler(BillingFailure.Rejected.class)
    ResponseEntity<BillingHttp.Error> rejected(BillingFailure.Rejected rejection, ServerWebExchange exchange) {
        var status = HttpStatus.valueOf(rejection.status());
        return ResponseEntity.status(status).body(BillingHttp.error(exchange, status, rejection.code()));
    }

    @ExceptionHandler({ServerWebInputException.class, DataBufferLimitException.class})
    ResponseEntity<BillingHttp.Error> requestError(RuntimeException failure, ServerWebExchange exchange) {
        boolean oversized = failure instanceof DataBufferLimitException
                || failure.getCause() instanceof DataBufferLimitException;
        return rejected((oversized ? BillingFailure.REQUEST_TOO_LARGE : BillingFailure.INVALID_REQUEST).rejection(),
                exchange);
    }

    record Accepted(UUID runId, UUID termId, UUID closureId, String status) {}

    record Status(UUID runId, UUID termId, String status, int expectedRegistrationCount,
                  int loadedRegistrationCount, int issuedInvoiceCount, int voidInvoiceCount,
                  String lastErrorCode, Instant completedAt) {}
}
