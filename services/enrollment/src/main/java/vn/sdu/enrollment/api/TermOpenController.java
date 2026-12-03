package vn.sdu.enrollment.api;

import java.util.UUID;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import vn.sdu.enrollment.application.TermCloseService;
import vn.sdu.enrollment.application.TermOpenService;
import vn.sdu.enrollment.application.TermOpenService.Actor;
import vn.sdu.enrollment.application.TermOpenService.Rejected;

@RestController
final class TermOpenController {
    private final TermOpenService service;
    private final TermCloseService closing;

    TermOpenController(TermOpenService service, TermCloseService closing) {
        this.service = service;
        this.closing = closing;
    }

    @PostMapping(path = "/internal/v1/terms/{id}/close", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Lifecycle> close(@PathVariable("id") String id, @RequestBody(required = false) byte[] body,
                          @AuthenticationPrincipal Jwt caller, ServerWebExchange exchange) {
        EnrollmentHttp.requireEmptyObject(body);
        UUID termId = EnrollmentHttp.uuid(id);
        var actor = new Actor(caller.getClaimAsString("iss"), caller.getSubject(), EnrollmentHttp.correlation(exchange));
        return Mono.fromSupplier(() -> {
            var closed = closing.close(termId, actor);
            var term = closed.term();
            return new Lifecycle(term.id(), "CLOSED", closed.version(), term.openAt().toInstant().toString(),
                    term.closeAt().toInstant().toString(), term.dueAt().toInstant().toString(), term.feePolicyId(),
                    closed.closureId(), closed.registrationCount(), closed.snapshotHash(), closed.closedAt().toInstant().toString());
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @PostMapping(path = "/internal/v1/terms/{id}/open", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Lifecycle> open(@PathVariable("id") String id, @RequestBody(required = false) byte[] body,
                         @AuthenticationPrincipal Jwt caller, ServerWebExchange exchange) {
        EnrollmentHttp.requireEmptyObject(body);
        UUID termId = EnrollmentHttp.uuid(id);
        var actor = new Actor(caller.getClaimAsString("iss"), caller.getSubject(), EnrollmentHttp.correlation(exchange));
        return Mono.fromSupplier(() -> {
            var opened = service.open(termId, actor);
            var term = opened.term();
            return new Lifecycle(term.id(), "OPEN", opened.version(), term.openAt().toInstant().toString(),
                    term.closeAt().toInstant().toString(), term.dueAt().toInstant().toString(), term.feePolicyId(),
                    null, null, null, null);
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @ExceptionHandler(Rejected.class)
    ResponseEntity<EnrollmentHttp.Error> rejected(Rejected error, ServerWebExchange exchange) {
        var status = HttpStatus.valueOf(error.status());
        return ResponseEntity.status(status).body(EnrollmentHttp.error(exchange, status, error.code()));
    }

    @ExceptionHandler({ServerWebInputException.class, DataBufferLimitException.class})
    ResponseEntity<EnrollmentHttp.Error> badRequest(RuntimeException error, ServerWebExchange exchange) {
        boolean oversized = error instanceof DataBufferLimitException || error.getCause() instanceof DataBufferLimitException;
        return rejected(oversized ? new Rejected(413, "REQUEST_TOO_LARGE") : new Rejected(400, "INVALID_REQUEST"), exchange);
    }

    record Lifecycle(UUID termId, String status, long version, String registrationOpenAt, String registrationCloseAt,
                     String paymentDueAt, UUID feePolicyId, UUID closureId, Integer registrationCount,
                     String snapshotHash, String closedAt) {}
}
