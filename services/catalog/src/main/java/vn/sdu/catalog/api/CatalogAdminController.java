package vn.sdu.catalog.api;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import vn.sdu.catalog.application.CatalogDraftCommands;
import vn.sdu.catalog.application.CatalogDraftCommands.Actor;
import vn.sdu.catalog.application.CatalogFailure;
import vn.sdu.catalog.domain.CatalogRecords.Course;
import vn.sdu.catalog.domain.CatalogRecords.Term;

@RestController
@RequestMapping(path = "/api/v1/admin", produces = MediaType.APPLICATION_JSON_VALUE)
class CatalogAdminController {
    private final CatalogDraftCommands commands;

    CatalogAdminController(CatalogDraftCommands commands) {
        this.commands = commands;
    }

    @PostMapping(path = "/terms", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<TermResponse>> createTerm(@RequestBody(required = false) byte[] body,
                                                    @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return run(() -> term(HttpStatus.CREATED, commands.createTerm(body, actor(jwt, exchange))));
    }

    @PatchMapping(path = "/terms/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<TermResponse>> patchTerm(@PathVariable("id") String id,
                                                    @RequestBody(required = false) byte[] body,
                                                    @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return run(() -> term(HttpStatus.OK, commands.patchTerm(CatalogHttp.uuid(id),
                exchange.getRequest().getHeaders().get(HttpHeaders.IF_MATCH), body, actor(jwt, exchange))));
    }

    @PostMapping(path = "/courses", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<CourseResponse>> createCourse(@RequestBody(required = false) byte[] body,
                                                        @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return run(() -> course(HttpStatus.CREATED, commands.createCourse(body, actor(jwt, exchange))));
    }

    @PatchMapping(path = "/courses/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<CourseResponse>> patchCourse(@PathVariable("id") String id,
                                                        @RequestBody(required = false) byte[] body,
                                                        @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return run(() -> course(HttpStatus.OK, commands.patchCourse(CatalogHttp.uuid(id),
                exchange.getRequest().getHeaders().get(HttpHeaders.IF_MATCH), body, actor(jwt, exchange))));
    }

    @ExceptionHandler(CatalogFailure.Rejected.class)
    ResponseEntity<CatalogHttp.Error> rejected(CatalogFailure.Rejected failure, ServerWebExchange exchange) {
        var status = HttpStatus.valueOf(failure.status());
        return ResponseEntity.status(status).body(CatalogHttp.error(exchange, status, failure.code()));
    }

    @ExceptionHandler({ServerWebInputException.class, DataBufferLimitException.class})
    ResponseEntity<CatalogHttp.Error> requestError(RuntimeException failure, ServerWebExchange exchange) {
        boolean oversized = failure instanceof DataBufferLimitException
                || failure.getCause() instanceof DataBufferLimitException;
        return rejected((oversized ? CatalogFailure.REQUEST_TOO_LARGE : CatalogFailure.INVALID_REQUEST).rejection(),
                exchange);
    }

    private static Actor actor(Jwt token, ServerWebExchange exchange) {
        return new Actor(token.getClaimAsString("iss"), token.getSubject(), CatalogHttp.correlationId(exchange));
    }

    private static ResponseEntity<TermResponse> term(HttpStatus status, Term term) {
        var response = new TermResponse(term.id(), term.code(), term.name(), term.openAt().toInstant(),
                term.closeAt().toInstant(), term.paymentDueAt().toInstant(), term.preparationStatus(),
                term.registrationStatus(), term.version());
        return ResponseEntity.status(status).eTag(etag(term.version())).body(response);
    }

    private static ResponseEntity<CourseResponse> course(HttpStatus status, Course course) {
        return ResponseEntity.status(status).eTag(etag(course.version()))
                .body(new CourseResponse(course.id(), course.code(), course.name(), course.defaultCredits(), course.version()));
    }

    private static String etag(long version) {
        return "\"" + version + "\"";
    }

    private static <T> Mono<T> run(Supplier<T> operation) {
        return Mono.fromSupplier(operation).subscribeOn(Schedulers.boundedElastic());
    }

    record TermResponse(UUID termId, String code, String name, Instant registrationOpenAt,
                        Instant registrationCloseAt, Instant paymentDueAt, String preparationStatus,
                        String registrationStatus, long version) {}

    record CourseResponse(UUID courseId, String code, String name, int defaultCredits, long version) {}
}
